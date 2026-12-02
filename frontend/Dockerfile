# syntax=docker/dockerfile:1
# Frontend estático (HTML, CSS e JavaScript puros, sem etapa de build) servido pelo nginx.
#   docker build -t frontend frontend

# Variante "unprivileged" do nginx oficial: roda sem root e já escuta em porta alta,
# como o Cloud Run espera. Alpine: imagem final com poucos MB.
FROM nginxinc/nginx-unprivileged:1.27-alpine

# O entrypoint da imagem aplica envsubst nos arquivos de /etc/nginx/templates.
COPY --chown=101:101 nginx.conf.template /etc/nginx/templates/default.conf.template
COPY index.html /usr/share/nginx/html/index.html
COPY css/ /usr/share/nginx/html/css/
COPY js/ /usr/share/nginx/html/js/

# Valores padrão para o docker compose. No Cloud Run, PORT vem da plataforma e
# GATEWAY_URL é configurada no serviço (console ou deploy).
ENV PORT=8080 \
    GATEWAY_URL=http://api-gateway:8080

EXPOSE 8080
