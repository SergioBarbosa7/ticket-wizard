#!/usr/bin/env bash
# Tabela com as URLs HTTPS públicas de cada serviço no Cloud Run (vai para o relatório).
#   ./infra/gcp/urls.sh
source "$(dirname "$0")/config.sh"

titulo "URLs públicas (HTTPS) no Cloud Run, região ${REGIAO}"
printf '| %-18s | %-9s | %s\n' "Serviço" "Protocolo" "URL"
for servico in frontend api-gateway "${SERVICOS_GRPC[@]}"; do
  protocolo=HTTP
  [[ $servico == *-service ]] && protocolo=gRPC
  printf '| %-18s | %-9s | %s\n' "$servico" "$protocolo" "$(url_do_servico "$servico")"
done

echo
echo "Abra o frontend no navegador. Teste rápido do Gateway:"
echo "  curl -s $(url_do_servico api-gateway)/actuator/health"
