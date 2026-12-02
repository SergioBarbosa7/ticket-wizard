#!/usr/bin/env bash
# Tabela com as URLs HTTPS de cada serviço no Cloud Run e o tipo de acesso (vai para o relatório).
#   ./infra/gcp/urls.sh
source "$(dirname "$0")/config.sh"

titulo "URLs no Cloud Run, região ${REGIAO}"
printf '| %-18s | %-24s | %s\n' "Serviço" "Acesso" "URL"
printf '| %-18s | %-24s | %s\n' frontend "público" "$(url_do_servico frontend)"
printf '| %-18s | %-24s | %s\n' api-gateway "público (JWT)" "$(url_do_servico api-gateway)"
for servico in "${SERVICOS_GRPC[@]}"; do
  printf '| %-18s | %-24s | %s\n' "$servico" "privado (IAM), gRPC" "$(url_do_servico "$servico")"
done

echo
echo "Abra o frontend no navegador. Teste rápido do Gateway:"
echo "  curl -s $(url_do_servico api-gateway)/actuator/health"
echo "Um serviço privado recusa quem não tem token (esperado: 403):"
echo "  curl -s -o /dev/null -w '%{http_code}\\n' $(url_do_servico usuarios-service)/"
