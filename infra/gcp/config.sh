#!/usr/bin/env bash
# Configuração compartilhada pelos scripts do GCP. Rode os scripts no Cloud Shell
# (já tem gcloud, docker e git) a partir da raiz do repositório.
# Qualquer valor pode ser trocado exportando a variável antes, por exemplo:
#   REGIAO=us-central1 ./infra/gcp/01-preparar-projeto.sh

set -euo pipefail

PROJETO=${PROJETO:-$(gcloud config get-value project 2>/dev/null)}
if [[ -z $PROJETO ]]; then
  echo "Defina o projeto: gcloud config set project <ID-DO-PROJETO>" >&2
  exit 1
fi

# São Paulo: mais perto do laboratório, menor latência na demonstração.
REGIAO=${REGIAO:-southamerica-east1}

# Artifact Registry (repositório Docker das imagens).
REPOSITORIO=${REPOSITORIO:-ticket-wizard}
REGISTRO="${REGIAO}-docker.pkg.dev/${PROJETO}/${REPOSITORIO}"
TAG=${TAG:-$(git rev-parse --short HEAD 2>/dev/null || date +%Y%m%d%H%M%S)}

# Cloud SQL (PostgreSQL 16 gerenciado). Uma instância, um banco por microsserviço.
INSTANCIA_SQL=${INSTANCIA_SQL:-ticket-wizard-db}
CONEXAO_SQL="${PROJETO}:${REGIAO}:${INSTANCIA_SQL}"
USUARIO_BANCO=ticket
BANCOS=(usuarios_db ingressos_db pedidos_db)

# Segredos no Secret Manager (entram no Cloud Run como variáveis de ambiente).
SEGREDO_SENHA_BANCO=ticket-db-senha
SEGREDO_JWT=ticket-jwt-secret

# Conta de serviço própria do sistema, com o mínimo de permissões.
CONTA_SERVICO_NOME=ticket-wizard-run
CONTA_SERVICO="${CONTA_SERVICO_NOME}@${PROJETO}.iam.gserviceaccount.com"

SERVICOS_GRPC=(usuarios-service ingressos-service pedidos-service)
COMPONENTES=(usuarios-service ingressos-service pedidos-service api-gateway frontend)

imagem() {
  echo "${REGISTRO}/$1:${TAG}"
}

url_do_servico() {
  gcloud run services describe "$1" --region "$REGIAO" --format 'value(status.url)' 2>/dev/null
}

titulo() {
  printf '\n\033[1;34m== %s ==\033[0m\n' "$*"
}
