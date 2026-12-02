#!/usr/bin/env bash
# Implanta os cinco componentes no Cloud Run, na ordem das dependências, ligando cada
# um às URLs HTTPS dos serviços de que ele depende.
#   TAG=<tag> ./infra/gcp/03-deploy.sh     (TAG padrão: commit atual)
source "$(dirname "$0")/config.sh"

# Configuração comum. Todas as variáveis ficam visíveis (e editáveis) no console do
# Cloud Run, na aba "Variáveis e secrets" de cada serviço.
COMUM=(--region "$REGIAO" --platform managed --service-account "$CONTA_SERVICO" --quiet)

# Serviços gRPC: HTTP/2 de ponta a ponta (--use-http2), Cloud SQL via conector,
# senha do banco vinda do Secret Manager. Uma instância sempre ligada para evitar a
# partida a frio da JVM na apresentação. Até 2 instâncias por serviço, com 3 conexões
# cada: cabe no limite de 25 conexões do Cloud SQL db-f1-micro.
implantar_grpc() {
  local servico=$1 banco=$2 variaveis_extras=${3:-}
  shift $(( $# < 3 ? $# : 3 ))
  titulo "Cloud Run: ${servico}"
  gcloud run deploy "$servico" "${COMUM[@]}" \
    --image "$(imagem "$servico")" \
    --use-http2 \
    --allow-unauthenticated \
    --cpu 1 --memory 512Mi --cpu-boost \
    --min-instances 1 --max-instances 2 \
    --set-env-vars "CLOUD_SQL_INSTANCE=${CONEXAO_SQL},DB_NAME=${banco},DB_USER=${USUARIO_BANCO},DB_POOL_SIZE=3${variaveis_extras}" \
    --set-secrets "DB_PASSWORD=${SEGREDO_SENHA_BANCO}:latest" \
    "$@"
}

implantar_grpc usuarios-service usuarios_db
implantar_grpc ingressos-service ingressos_db
URL_INGRESSOS=$(url_do_servico ingressos-service)

# O pedidos-service tem uma tarefa em segundo plano (reprocessar pedidos PENDENTES):
# CPU sempre alocada, mesmo fora das requisições.
implantar_grpc pedidos-service pedidos_db ",INGRESSOS_SERVICE_HOST=${URL_INGRESSOS}" \
  --no-cpu-throttling

URL_USUARIOS=$(url_do_servico usuarios-service)
URL_PEDIDOS=$(url_do_servico pedidos-service)

# O navegador envia o cabeçalho Origin com o endereço do frontend, e o nginx o repassa
# ao Gateway: sem liberar essa origem no CORS, login e cadastro recebem 403. O Cloud Run
# atende o frontend em dois endereços: o determinístico (com o número do projeto) e o
# antigo (com hash, conhecido só depois da primeira implantação do frontend).
NUMERO_PROJETO=$(gcloud projects describe "$PROJETO" --format 'value(projectNumber)')
ORIGENS_CORS="https://frontend-${NUMERO_PROJETO}.${REGIAO}.run.app"
URL_FRONTEND_ATUAL=$(url_do_servico frontend)
if [[ -n "$URL_FRONTEND_ATUAL" && "$URL_FRONTEND_ATUAL" != "$ORIGENS_CORS" ]]; then
  ORIGENS_CORS="${ORIGENS_CORS},${URL_FRONTEND_ATUAL}"
fi

titulo "Cloud Run: api-gateway"
# "^@^" troca o separador das variáveis para @, porque CORS_ORIGINS tem vírgulas.
gcloud run deploy api-gateway "${COMUM[@]}" \
  --image "$(imagem api-gateway)" \
  --allow-unauthenticated \
  --cpu 1 --memory 768Mi --cpu-boost \
  --min-instances 1 --max-instances 3 \
  --set-env-vars "^@^USUARIOS_SERVICE_HOST=${URL_USUARIOS}@INGRESSOS_SERVICE_HOST=${URL_INGRESSOS}@PEDIDOS_SERVICE_HOST=${URL_PEDIDOS}@CORS_ORIGINS=${ORIGENS_CORS}" \
  --set-secrets "JWT_SECRET=${SEGREDO_JWT}:latest"
URL_GATEWAY=$(url_do_servico api-gateway)

titulo "Cloud Run: frontend"
gcloud run deploy frontend "${COMUM[@]}" \
  --image "$(imagem frontend)" \
  --allow-unauthenticated \
  --cpu 1 --memory 256Mi \
  --min-instances 0 --max-instances 3 \
  --set-env-vars "GATEWAY_URL=${URL_GATEWAY}"

"$(dirname "$0")/urls.sh"
