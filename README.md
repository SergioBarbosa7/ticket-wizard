# Ticket Wizard — Fase 3 (contêineres e serviços gerenciados no GCP)

Sistema de venda de ingressos. O navegador fala HTTP/JSON com um API Gateway (Spring Boot),
que autentica por JWT, valida o payload e despacha para três microsserviços Java por gRPC.
Cada microsserviço persiste no seu próprio banco PostgreSQL.

Na Fase 3 a aplicação saiu das VMs do Compute Engine: cada componente é uma imagem Docker
publicada no **Artifact Registry** e roda no **Cloud Run**, com HTTPS gerenciado pelo Google.
O banco é um **Cloud SQL para PostgreSQL 16**, os segredos ficam no **Secret Manager** e os
logs vão para o **Cloud Logging**. Nenhuma VM fica ligada.

## Integrantes

| Nome                          | Matrícula   |
|-------------------------------|-------------|
| Sérgio Natan Costa Barbosa    | 202006577   |
| Guilherme dos Santos Silva    | 202011563   |

## Arquitetura no GCP

```text
Navegador
   |  HTTPS (certificado gerenciado pelo Cloud Run)
   v
frontend            Cloud Run · nginx      arquivos estáticos + proxy de /api/* para o Gateway
   |  HTTPS
   v
api-gateway         Cloud Run · Spring Boot   JWT · validação · JSON <-> Protobuf · retentativas · disjuntor
   |                    |                         |
   | gRPC/HTTPS         | gRPC/HTTPS              | gRPC/HTTPS   (HTTP/2 de ponta a ponta, --use-http2)
   v                    v                         v
usuarios-service    pedidos-service ──gRPC/HTTPS──> ingressos-service      (Cloud Run)
   |                    |  retentativas + disjuntor     |
   |                    |  reprocessador de PENDENTES   |  emissão idempotente por pedido_id
   v                    v                               v
usuarios_db          pedidos_db                    ingressos_db
              Cloud SQL para PostgreSQL 16 (uma instância, um banco por serviço)
              conexão pelo conector oficial do Cloud SQL (IAM + TLS, sem IP liberado)

Artifact Registry: imagens · Secret Manager: senha do banco e chave JWT · Cloud Logging: logs de todos
```

**Acesso.** Só `frontend` e `api-gateway` aceitam chamadas anônimas da internet (o Gateway se protege
com JWT; só `/api/auth/**` é pública). `usuarios-service`, `ingressos-service` e `pedidos-service` são
**privados**: o Cloud Run recusa com 403 quem não traz um token de identidade do Google, e só a conta de
serviço `ticket-wizard-run` tem `roles/run.invoker` neles. O Gateway e o `pedidos-service` anexam o token
a cada chamada gRPC (`TokenDeIdentidade`, no `cliente-grpc`), obtido do servidor de metadados do Cloud Run.

| Módulo              | Papel                                                                          | Onde roda        |
|---------------------|--------------------------------------------------------------------------------|------------------|
| `frontend`          | Interface web (HTML/CSS/JS puros) servida por nginx; só chama `/api/*`          | Cloud Run (público) |
| `api-gateway`       | Spring Boot: filtro JWT, validação, status HTTP, tradução JSON ⇄ Protobuf       | Cloud Run (público) |
| `usuarios-service`  | gRPC: cadastro e autenticação (hash PBKDF2), papéis                            | Cloud Run (privado) |
| `ingressos-service` | gRPC: categorias, estoque e emissão de ingressos (idempotente)                 | Cloud Run (privado) |
| `pedidos-service`   | gRPC: pedidos; cliente do `ingressos-service`; reprocessa pedidos pendentes    | Cloud Run (privado) |
| `contratos-grpc`    | Contratos `.proto` e classes geradas (`usuarios`, `ingressos`, `pedidos`)      | biblioteca       |
| `cliente-grpc`      | Lado cliente do gRPC: canal TLS/texto puro, retentativas, disjuntor            | biblioteca       |
| `base-servicos`     | Servidor gRPC, conexão com Cloud SQL/PostgreSQL, Flyway, falha simulada        | biblioteca       |

- O frontend nunca fala com os serviços gRPC nem com o banco.
- Nenhum serviço lê o banco de outro: quem precisa do dado alheio chama o dono por gRPC.
- Decisões de projeto em [docs/arquitetura.md](docs/arquitetura.md). Relatório em
  [docs/relatorio-fase-3.pdf](docs/relatorio-fase-3.pdf).

## Tolerância a falhas

| Mecanismo | Onde | O que faz |
|---|---|---|
| **Prazo (deadline)** | toda chamada gRPC | Nenhuma chamada espera para sempre: 8 s no Gateway, 25 s no `RealizarPedido`, 5 s por tentativa do pedidos ao ingressos. |
| **Retentativas automáticas** | Gateway (leituras) e pedidos → ingressos | Até 3 tentativas em `UNAVAILABLE`/`DEADLINE_EXCEEDED`, com backoff exponencial (300 ms, 600 ms...) e jitter. Erros de negócio não são repetidos. |
| **Idempotência** | `ingressos-service.EmitirIngressos` | A tabela `emissoes` guarda a emissão de cada `pedido_id`. Repetir a chamada devolve os mesmos ingressos, sem baixar estoque de novo. É o que torna seguro repetir uma escrita. |
| **Disjuntor (circuit breaker)** | Gateway (um por serviço) e pedidos → ingressos | Depois de 3 chamadas seguidas sem resposta, abre por 20 s e responde na hora, sem esperar timeouts. Depois deixa passar uma chamada de teste; se der certo, fecha. |
| **Degradação controlada** | `pedidos-service` | Com o `ingressos-service` fora do ar, o pedido é aceito como **PENDENTE** (HTTP 202) em vez de dar erro. |
| **Reprocessamento** | `pedidos-service` | A cada 15 s, uma tarefa em segundo plano reenvia os pedidos PENDENTES (com o mesmo `pedido_id`). Quando o serviço volta, eles viram CONFIRMADO sem o usuário comprar de novo. |
| **Escalonamento e reinício gerenciados** | Cloud Run | Instância que trava ou fica sem memória (`ExitOnOutOfMemoryError`) é substituída; escala de 0 a 3 instâncias; a primeira requisição depois de um período ocioso inclui a partida a frio da JVM. |

Para a demonstração, a variável `FALHA_SIMULADA_PERCENTUAL` (0 a 100) faz um serviço recusar
essa porcentagem das chamadas com `UNAVAILABLE`: 50 simula instabilidade, 100 simula o serviço caído.

## API REST (Gateway)

Todas as rotas, exceto `/api/auth/*`, exigem `Authorization: Bearer <token>`.

| Método e rota          | Auth                | Sucesso | Erros                      |
|------------------------|---------------------|---------|----------------------------|
| `POST /api/auth/register` | pública          | 201     | 400, 409 (e-mail repetido) |
| `POST /api/auth/login`    | pública          | 200     | 400, 401                   |
| `GET  /api/categorias`    | JWT              | 200     | 401, 503                   |
| `POST /api/categorias`    | JWT, `ORGANIZADOR` | 201   | 400, 401, 403, 409         |
| `POST /api/pedidos`       | JWT              | 201 (confirmado), 202 (pendente) | 400, 401, 404, 409 |
| `GET  /api/pedidos`       | JWT (só os do próprio usuário) | 200 | 401         |
| `GET  /api/ingressos`     | JWT (só os do próprio usuário) | 200 | 401, 503    |

Status gRPC traduzidos pelo Gateway: `INVALID_ARGUMENT` → 400, `UNAUTHENTICATED` → 401,
`PERMISSION_DENIED` → 403, `NOT_FOUND` → 404, `ALREADY_EXISTS`/`FAILED_PRECONDITION` → 409,
`UNAVAILABLE` → 503, `DEADLINE_EXCEEDED` → 504.

## Imagens Docker

Um `Dockerfile` por componente, todos multi-stage:

| Componente | Dockerfile | Build → execução |
|---|---|---|
| `usuarios-service`, `ingressos-service`, `pedidos-service` | `<modulo>/Dockerfile` | JDK + Maven → **JRE 21 Alpine**, dependências numa camada e o jar do serviço em outra |
| `api-gateway` | `api-gateway/Dockerfile` | JDK + Maven → extração em camadas do Spring Boot → **JRE 21 Alpine** |
| `frontend` | `frontend/Dockerfile` | **nginx-unprivileged Alpine**, configuração por modelo (`nginx.conf.template`) |

Boas práticas aplicadas: compilador e código-fonte ficam fora da imagem final; usuário sem root;
`.dockerignore` enxuto; camadas ordenadas da que menos muda para a que mais muda; estágio de
build idêntico nos quatro Dockerfiles Java, para o Cloud Build compilar uma vez só; JVM ajustada
para contêiner (`MaxRAMPercentage`, GC serial, `ExitOnOutOfMemoryError`).

## Implantação no GCP

Tudo roda pelo **Cloud Shell** (já tem `gcloud`, `docker` e `git`), a partir da raiz do repositório.
Os scripts ficam em [`infra/gcp/`](infra/gcp) e a configuração comum em `infra/gcp/config.sh`
(região padrão `southamerica-east1`).

```bash
git clone https://github.com/SergioBarbosa7/ticket-wizard.git && cd ticket-wizard
gcloud config set project <ID-DO-PROJETO>

./infra/gcp/01-preparar-projeto.sh   # uma vez: APIs, Artifact Registry, Cloud SQL, segredos, conta de serviço
./infra/gcp/02-build.sh              # Cloud Build: constrói as 5 imagens e publica no Artifact Registry
./infra/gcp/03-deploy.sh             # Cloud Run: implanta na ordem e liga as URLs entre os serviços
./infra/gcp/05-remover-vms.sh        # fim da migração: exclui as VMs das fases anteriores
./infra/gcp/urls.sh                  # tabela com as URLs HTTPS e o tipo de acesso de cada serviço
```

| Script | Faz |
|---|---|
| `01-preparar-projeto.sh` | Ativa as APIs; cria o repositório `ticket-wizard` no Artifact Registry, a instância Cloud SQL `ticket-wizard-db` (PostgreSQL 16, `db-f1-micro`) com os bancos `usuarios_db`, `ingressos_db` e `pedidos_db`, os segredos `ticket-db-senha` e `ticket-jwt-secret` (valores aleatórios) e a conta de serviço `ticket-wizard-run` com só `cloudsql.client` e acesso aos dois segredos. Pode ser executado de novo. |
| `02-build.sh` | `gcloud builds submit` com o [`cloudbuild.yaml`](cloudbuild.yaml). Com `--local`, usa o Docker da máquina. |
| `03-deploy.sh` | `gcloud run deploy` dos cinco serviços, todos de 0 a 3 instâncias. Serviços gRPC com `--use-http2` e `--no-allow-unauthenticated` (a conta de serviço recebe `run.invoker` em cada um); o pedidos-service com CPU sempre alocada (reprocessador). |
| `04-simular-falha.sh N` | Muda `FALHA_SIMULADA_PERCENTUAL` do `ingressos-service` para N (gera nova revisão). |
| `05-remover-vms.sh` | Lista e, com confirmação, exclui as VMs do Compute Engine. |

As tabelas são criadas pelas migrações Flyway (`<servico>/src/main/resources/db/migration`) na
subida de cada serviço; não há passo manual no banco.

### Variáveis de ambiente no Cloud Run

Ficam visíveis e editáveis no console: **Cloud Run → serviço → Editar e implantar nova revisão →
Variáveis e secrets**.

| Variável | Serviços | Valor no GCP |
|---|---|---|
| `CLOUD_SQL_INSTANCE` | os três serviços gRPC | `<projeto>:southamerica-east1:ticket-wizard-db` |
| `DB_NAME`, `DB_USER`, `DB_POOL_SIZE` | os três serviços gRPC | `<servico>_db`, `ticket`, `2` |
| `DB_PASSWORD` | os três serviços gRPC | segredo `ticket-db-senha` (Secret Manager) |
| `INGRESSOS_SERVICE_HOST` | pedidos-service, api-gateway | URL `https://ingressos-service-....run.app` |
| `USUARIOS_SERVICE_HOST`, `PEDIDOS_SERVICE_HOST` | api-gateway | URLs dos serviços |
| `JWT_SECRET` | api-gateway | segredo `ticket-jwt-secret` (Secret Manager) |
| `GATEWAY_URL` | frontend | URL `https://api-gateway-....run.app` |
| `FALHA_SIMULADA_PERCENTUAL` | serviços gRPC | ausente (= 0); só na demonstração |
| `RETENTATIVAS_MAX`, `DISJUNTOR_FALHAS_PARA_ABRIR`, `DISJUNTOR_SEGUNDOS_ABERTO`, `REPROCESSAR_A_CADA_SEGUNDOS` | gateway / pedidos | padrões 3, 3, 20, 15 |

Os endereços gRPC aceitam `host:porta` (texto puro, rede local) ou a URL `https://...run.app`
(TLS na porta 443). `PORT` é definida pelo próprio Cloud Run.

## Demonstração

**Fluxo de ponta a ponta.** Abra a URL do `frontend`, cadastre um organizador e um comprador,
crie uma categoria e compre. O mesmo fluxo pela linha de comando:

```bash
BASE_URL=https://api-gateway-....run.app ./infra/demo.sh
```

**Persistência real.** Cloud SQL → `ticket-wizard-db` → **Cloud SQL Studio**, banco `pedidos_db`:

```sql
select status, quantidade, valor_total_centavos, criado_em from pedidos order by criado_em desc;
```

**Queda de um microsserviço.**

```bash
./infra/gcp/04-simular-falha.sh 100   # ingressos-service "cai"
```

1. Compre no frontend: o pedido é aceito como **PENDENTE** (HTTP 202); o catálogo mostra
   "serviço indisponível" (503) em vez de travar.
2. Nos logs: `tentativa 1/3 falhou`, `Disjuntor de ingressos-service ABERTO`, `recusada: disjuntor ABERTO`.
3. `./infra/gcp/04-simular-falha.sh 0` — o serviço volta. Em até ~15 s o reprocessador conclui os
   pedidos: em **Meus pedidos** eles passam a **Confirmado** sozinhos (a tela se atualiza).

Com `04-simular-falha.sh 50` (falhas intermitentes), as compras continuam dando certo e os logs
mostram `respondeu na tentativa 2/3`.

**Logs.** Cloud Logging → Explorador de registros:

```text
resource.type="cloud_run_revision"
("tentativa" OR "Disjuntor" OR "PENDENTE" OR "CONFIRMADO" OR "Reprocessando" OR "Falha simulada")
```

**Sem VMs.** Compute Engine → Instâncias de VM vazio, ou `gcloud compute instances list`
(saída `Listed 0 items.`).

**Serviços privados.** Uma chamada direta a um serviço gRPC, sem token, é recusada pelo Cloud Run:

```bash
curl -s -o /dev/null -w '%{http_code}\n' https://usuarios-service-....run.app/   # 403
```

No console, Cloud Run → `usuarios-service` → **Segurança**: "Exigir autenticação". Já o `frontend` e o
`api-gateway` aceitam acesso público.

**Antes de apresentar.** Os serviços escalam a zero: faça login, abra o catálogo e "Meus pedidos" para
acordar os três serviços (a primeira chamada paga a partida a frio da JVM).

## Execução local (Docker Compose)

O mesmo conjunto de imagens, com PostgreSQL em contêiner no lugar do Cloud SQL:

```bash
cp .env.example .env        # troque POSTGRES_PASSWORD e JWT_SECRET (mín. 32 caracteres)
docker compose up --build
FALHA_INGRESSOS=100 docker compose up -d ingressos-service   # simula a queda localmente
```

| O quê                | Onde                                   |
|----------------------|----------------------------------------|
| Interface            | http://localhost (`FRONTEND_PORT`)     |
| API Gateway          | http://localhost:8080 (`GATEWAY_PORT`) |
| PostgreSQL (loopback)| `127.0.0.1:5433` (`POSTGRES_HOST_PORT`), usuário `ticket` |

Sem Docker: JDK 21 e um PostgreSQL com os três bancos (`infra/postgres/init/01-criar-bancos.sql`).

```bash
./mvnw clean install
export DB_PASSWORD=...        # DB_URL e DB_USER têm padrão (localhost, "ticket")
java -jar ingressos-service/target/ingressos-service-1.0.0-SNAPSHOT.jar   # idem usuarios e pedidos
JWT_SECRET=... java -jar api-gateway/target/api-gateway-1.0.0-SNAPSHOT.jar
```

## Limitações conhecidas

- O Gateway é público (protegido por JWT) porque o nginx do frontend o chama sem token do Google.
  Torná-lo privado exigiria rede VPC ou um intermediário que assine tokens para o nginx.
- Todos os serviços escalam a zero. Com o `pedidos-service` sem instância ativa, o reprocessador não
  roda: pedidos PENDENTES só são concluídos quando alguma chamada (por exemplo, a tela "Meus pedidos")
  reativar o serviço. Para garantir o reprocessamento, use `--min-instances 1` nele.
- A primeira requisição depois de um período ocioso paga a partida a frio da JVM (alguns segundos); antes
  de uma demonstração, faça login e abra o catálogo e "Meus pedidos" para acordar os três serviços.
- Sem limite de tentativas no login e sem renovação de token (expira em 1 hora).
- O papel (`COMPRADOR`/`ORGANIZADOR`) é escolhido no cadastro.
- Os três bancos usam o mesmo usuário PostgreSQL (`ticket`); a separação é por banco, não por credencial.
- Cadastro de usuário e de categoria não são repetidos automaticamente (não são idempotentes);
  numa falha o usuário recebe 503 e tenta de novo.
