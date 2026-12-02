#!/usr/bin/env bash
# Constrói as imagens e publica no Artifact Registry.
#   ./infra/gcp/02-build.sh           # no Cloud Build (padrão)
#   ./infra/gcp/02-build.sh --local   # com o Docker da máquina (ex.: Cloud Shell)
source "$(dirname "$0")/config.sh"
cd "$(git rev-parse --show-toplevel)"

titulo "Imagens com a tag ${TAG} em ${REGISTRO}"

if [[ ${1:-} == --local ]]; then
  gcloud auth configure-docker "${REGIAO}-docker.pkg.dev" --quiet
  export DOCKER_BUILDKIT=1
  for componente in "${COMPONENTES[@]}"; do
    titulo "docker build ${componente}"
    if [[ $componente == frontend ]]; then
      docker build -t "$(imagem "$componente")" frontend
    else
      docker build -f "${componente}/Dockerfile" -t "$(imagem "$componente")" .
    fi
    docker push "$(imagem "$componente")"
  done
else
  gcloud builds submit . \
    --region "$REGIAO" \
    --config cloudbuild.yaml \
    --substitutions "_REGISTRO=${REGISTRO},_TAG=${TAG}"
fi

titulo "Imagens publicadas"
gcloud artifacts docker images list "$REGISTRO" --include-tags --filter "tags:${TAG}"
echo "Próximo passo: TAG=${TAG} ./infra/gcp/03-deploy.sh"
