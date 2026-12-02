#!/usr/bin/env bash
# Prepara o projeto GCP uma única vez: APIs, Artifact Registry, Cloud SQL, segredos e
# conta de serviço. Pode ser executado de novo: o que já existe é mantido.
#   ./infra/gcp/01-preparar-projeto.sh
source "$(dirname "$0")/config.sh"

titulo "Projeto ${PROJETO}, região ${REGIAO}"

titulo "Ativando as APIs"
gcloud services enable \
  run.googleapis.com \
  artifactregistry.googleapis.com \
  cloudbuild.googleapis.com \
  sqladmin.googleapis.com \
  secretmanager.googleapis.com \
  logging.googleapis.com

titulo "Artifact Registry: repositório ${REPOSITORIO}"
if ! gcloud artifacts repositories describe "$REPOSITORIO" --location "$REGIAO" >/dev/null 2>&1; then
  gcloud artifacts repositories create "$REPOSITORIO" \
    --repository-format docker --location "$REGIAO" \
    --description "Imagens do Ticket Wizard"
fi

titulo "Segredos no Secret Manager"
criar_segredo() {
  local nome=$1 valor=$2
  if ! gcloud secrets describe "$nome" >/dev/null 2>&1; then
    printf '%s' "$valor" | gcloud secrets create "$nome" --replication-policy automatic --data-file -
    echo "Segredo $nome criado."
  else
    echo "Segredo $nome já existe (mantido)."
  fi
}
criar_segredo "$SEGREDO_SENHA_BANCO" "$(openssl rand -base64 24 | tr -d '/+=')"
criar_segredo "$SEGREDO_JWT" "$(openssl rand -base64 48)"

titulo "Cloud SQL: instância ${INSTANCIA_SQL} (a criação leva de 5 a 10 minutos)"
if ! gcloud sql instances describe "$INSTANCIA_SQL" >/dev/null 2>&1; then
  # Menor máquina disponível: suficiente para a disciplina. Backups automáticos ligados.
  gcloud sql instances create "$INSTANCIA_SQL" \
    --database-version POSTGRES_16 \
    --edition enterprise \
    --tier db-f1-micro \
    --region "$REGIAO" \
    --storage-size 10GB \
    --backup-start-time 03:00
fi
for banco in "${BANCOS[@]}"; do
  gcloud sql databases describe "$banco" --instance "$INSTANCIA_SQL" >/dev/null 2>&1 \
    || gcloud sql databases create "$banco" --instance "$INSTANCIA_SQL"
done
SENHA_BANCO=$(gcloud secrets versions access latest --secret "$SEGREDO_SENHA_BANCO")
if gcloud sql users list --instance "$INSTANCIA_SQL" --format 'value(name)' | grep -qx "$USUARIO_BANCO"; then
  gcloud sql users set-password "$USUARIO_BANCO" --instance "$INSTANCIA_SQL" --password "$SENHA_BANCO"
else
  gcloud sql users create "$USUARIO_BANCO" --instance "$INSTANCIA_SQL" --password "$SENHA_BANCO"
fi
unset SENHA_BANCO

titulo "Conta de serviço ${CONTA_SERVICO}"
if ! gcloud iam service-accounts describe "$CONTA_SERVICO" >/dev/null 2>&1; then
  gcloud iam service-accounts create "$CONTA_SERVICO_NOME" --display-name "Ticket Wizard no Cloud Run"
fi
# Uma conta recém-criada leva alguns segundos para o IAM reconhecer: tenta de novo.
com_espera() {
  local tentativa
  for tentativa in 1 2 3 4 5 6 7 8 9 10; do
    "$@" >/dev/null 2>&1 && return 0
    echo "  aguardando a conta de serviço propagar no IAM (tentativa ${tentativa}/10)..."
    sleep 10
  done
  "$@" >/dev/null
}
# Só o necessário: conectar no Cloud SQL e ler os dois segredos.
com_espera gcloud projects add-iam-policy-binding "$PROJETO" \
  --member "serviceAccount:${CONTA_SERVICO}" --role roles/cloudsql.client --condition None
for segredo in "$SEGREDO_SENHA_BANCO" "$SEGREDO_JWT"; do
  com_espera gcloud secrets add-iam-policy-binding "$segredo" \
    --member "serviceAccount:${CONTA_SERVICO}" --role roles/secretmanager.secretAccessor
done
echo "Permissões concedidas: cloudsql.client e acesso aos segredos."

titulo "Permissões do Cloud Build"
# Projetos novos rodam o Cloud Build com a conta padrão do Compute Engine: ela precisa
# gravar no Artifact Registry e escrever logs.
NUMERO_PROJETO=$(gcloud projects describe "$PROJETO" --format 'value(projectNumber)')
for conta in "${NUMERO_PROJETO}-compute@developer.gserviceaccount.com" \
             "${NUMERO_PROJETO}@cloudbuild.gserviceaccount.com"; do
  for papel in roles/artifactregistry.writer roles/logging.logWriter roles/storage.objectViewer; do
    gcloud projects add-iam-policy-binding "$PROJETO" \
      --member "serviceAccount:${conta}" --role "$papel" --condition None >/dev/null 2>&1 || true
  done
done

titulo "Pronto"
echo "Conexão do Cloud SQL: ${CONEXAO_SQL}"
echo "Próximo passo: ./infra/gcp/02-build.sh"
