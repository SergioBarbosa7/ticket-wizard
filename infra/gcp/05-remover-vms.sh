#!/usr/bin/env bash
# Fim da migração: lista as VMs do Compute Engine (usadas nas fases 1 e 2) e as exclui.
# Pede confirmação antes de excluir. Ao final, a lista precisa estar vazia.
#   ./infra/gcp/05-remover-vms.sh
source "$(dirname "$0")/config.sh"

titulo "VMs do Compute Engine no projeto ${PROJETO}"
VMS=$(gcloud compute instances list --format 'value(name,zone.basename())' 2>/dev/null || true)
if [[ -z $VMS ]]; then
  echo "Nenhuma VM encontrada. A aplicação roda só em serviços gerenciados."
  exit 0
fi
gcloud compute instances list

read -r -p "Excluir TODAS as VMs listadas acima? Isso não pode ser desfeito. [s/N] " resposta
if [[ $resposta != [sS] ]]; then
  echo "Nada foi excluído."
  exit 0
fi

while read -r nome zona; do
  gcloud compute instances delete "$nome" --zone "$zona" --quiet
done <<<"$VMS"

titulo "Conferência"
gcloud compute instances list
