#!/usr/bin/env bash
# Demonstração de tolerância a falhas: muda a porcentagem de chamadas que o
# ingressos-service recusa com UNAVAILABLE. O Cloud Run cria uma nova revisão com a
# variável alterada (o mesmo que editar a variável no console).
#
#   ./infra/gcp/04-simular-falha.sh 100   # serviço "caído": pedidos ficam PENDENTES
#   ./infra/gcp/04-simular-falha.sh 50    # falhas intermitentes: as retentativas resolvem
#   ./infra/gcp/04-simular-falha.sh 0     # volta ao normal: o reprocessador conclui os pendentes
#
# Outro serviço: SERVICO=usuarios-service ./infra/gcp/04-simular-falha.sh 100
source "$(dirname "$0")/config.sh"

PERCENTUAL=${1:?informe a porcentagem de falhas, de 0 a 100}
SERVICO=${SERVICO:-ingressos-service}

titulo "${SERVICO}: FALHA_SIMULADA_PERCENTUAL=${PERCENTUAL}"
gcloud run services update "$SERVICO" --region "$REGIAO" --quiet \
  --update-env-vars "FALHA_SIMULADA_PERCENTUAL=${PERCENTUAL}"

echo
echo "Logs no Cloud Logging (filtro para colar no Explorador de registros):"
echo "  resource.type=\"cloud_run_revision\""
echo "  (\"tentativa\" OR \"Disjuntor\" OR \"PENDENTE\" OR \"Reprocessando\" OR \"Falha simulada\")"
