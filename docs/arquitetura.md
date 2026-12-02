# Arquitetura — Fase 3

## Visão geral

Quatro processos Java e um frontend estático, cada um numa imagem Docker e num serviço do
Cloud Run. Os bancos ficam numa instância Cloud SQL para PostgreSQL 16.

```text
Navegador ──HTTPS──> frontend (Cloud Run, nginx) ──HTTPS /api──> api-gateway (Cloud Run, Spring Boot)
                                                                     │ gRPC sobre HTTPS (HTTP/2)
                              ┌──────────────────────────────────────┼───────────────────────┐
                              v                                      v                       v
                      usuarios-service                       pedidos-service ──gRPC──> ingressos-service
                              │                                      │                       │
                         usuarios_db                            pedidos_db              ingressos_db
                         (Cloud SQL para PostgreSQL 16: uma instância, um banco por serviço)
```

Serviços gerenciados usados: Cloud Run (computação, HTTPS, escalonamento), Artifact Registry
(imagens), Cloud Build (build das imagens), Cloud SQL (banco), Secret Manager (segredos),
Cloud Logging (logs) e IAM (conta de serviço própria).

## Responsabilidades

| Componente          | Faz                                                                                   | Não faz                          |
|---------------------|---------------------------------------------------------------------------------------|----------------------------------|
| `frontend`          | Telas, guarda o token em `sessionStorage`, chama `/api/*`                             | Falar com gRPC ou com o banco    |
| `api-gateway`       | JWT, validação do payload, status HTTP, JSON ⇄ Protobuf, escolhe o serviço de destino | Regra de negócio, banco          |
| `usuarios-service`  | Cadastro, hash de senha, autenticação de credenciais, papel                           | Emitir o token                   |
| `ingressos-service` | Categorias, estoque, emissão de ingressos                                             | Saber de pedidos                 |
| `pedidos-service`   | Registrar e fechar pedidos; chama o `ingressos-service` para emitir                   | Ser dono do estoque              |

O `usuarios-service` existe porque a autenticação precisa de usuários guardados em banco real;
um usuário fixo no Gateway seria dado estático. Assim o Gateway fica sem estado e sem banco.

## Decisões

- **Banco por serviço, mesma instância.** Cada serviço só conhece o seu banco. Migrações Flyway
  (`src/main/resources/db/migration` de cada serviço) rodam na subida.
- **JDBC puro + HikariCP.** Um repositório por agregado (`CategoriaRepositorio`, `PedidoRepositorio`...),
  recebendo a `Connection` do chamador; a transação é aberta na camada de serviço (`Transacao.executar`).
  Mantém o estilo da Fase 1 (sem framework nos serviços) e deixa a camada de dados explícita.
- **Erro como status gRPC.** Na Fase 1 o erro voltava dentro da mensagem (`status = "ERRO"`). Agora o serviço
  lança `INVALID_ARGUMENT`, `NOT_FOUND`, `FAILED_PRECONDITION`..., e o Gateway traduz para HTTP. Um interceptor
  (`TratadorDeExcecoes`) converte as exceções em respostas gRPC; qualquer exceção inesperada vira `INTERNAL`
  sem vazar detalhe ao cliente.
- **Dinheiro em centavos (`int64`)**, nunca `double`; combina com `BIGINT` no banco.
- **Estoque sem corrida.** A baixa é um único `UPDATE ... SET quantidade_disponivel = quantidade_disponivel - n
  WHERE id = ? AND quantidade_disponivel >= n RETURNING ...`, na mesma transação que insere os ingressos. Além
  disso, um `CHECK` no banco impede estoque negativo.
- **JWT no Gateway.** HS256, claims `sub` (id), `papel`, `iss`, `exp`. Filtro de servlet (`FiltroJwt`) antes dos
  controllers: sem token, malformado, expirado, chave errada ou `alg: none` → 401, sem tocar nos serviços.
  Só `/api/auth/**` é público. A chave vem de `JWT_SECRET` e o Gateway não sobe com menos de 32 caracteres.
- **Autorização por papel.** `POST /api/categorias` exige `ORGANIZADOR` (403 caso contrário).
- **Validação em duas camadas.** Bean Validation nos DTOs do Gateway (400 com a lista de campos) e de novo nos
  serviços, que são donos das invariantes.
- **Senha.** PBKDF2-HMAC-SHA256 (600 000 iterações) do JDK, sal aleatório, comparação em tempo constante. Quando o
  e-mail não existe, a senha é conferida contra um hash falso, para login inexistente e senha errada terem a mesma
  resposta e o mesmo tempo.
- **Prazo em toda chamada gRPC**, calculado por chamada: 8 s do Gateway, 25 s no `RealizarPedido` (que pode
  esperar as retentativas internas) e 5 s por tentativa do pedidos ao ingressos.
- **Pedido entre dois bancos, sem transação distribuída.** `PENDENTE` → chamada ao `ingressos-service` →
  `CONFIRMADO` ou `FALHOU`. Recusa de negócio (estoque, categoria inexistente) fecha como `FALHOU` com o motivo.
  Falha de infraestrutura (timeout, serviço fora do ar) deixa `PENDENTE`, e o `ReprocessadorDePedidos` conclui
  depois (ver Resiliência).
- **Segredos fora do repositório.** No GCP, a senha do banco e a chave JWT ficam no Secret Manager e entram
  no Cloud Run como variáveis de ambiente. Localmente, `.env` está no `.gitignore`; só o `.env.example` é versionado. A senha do banco
  não tem valor padrão no código.

## Resiliência

O caminho crítico é a compra: Gateway → `pedidos-service` → `ingressos-service`. As peças, de fora para dentro:

1. **Disjuntor** (`cliente-grpc/Disjuntor`). Um por serviço de destino, no Gateway e no `pedidos-service`.
   Estados `FECHADO` → `ABERTO` (3 chamadas seguidas sem resposta; recusa na hora por 20 s) → `MEIO_ABERTO`
   (libera uma chamada de teste) → `FECHADO`. Conta só falhas de infraestrutura: erro de negócio prova que o
   serviço está de pé.
2. **Retentativa com backoff exponencial e jitter** (`cliente-grpc/ChamadaResiliente`). Até 3 tentativas,
   esperas de ~300 ms e ~600 ms (sorteadas entre 50% e 100%, para os clientes não repetirem juntos). Só em
   `UNAVAILABLE` e `DEADLINE_EXCEEDED`, e só em operações idempotentes: leituras no Gateway e `EmitirIngressos`.
   `RealizarPedido`, cadastro de usuário e de categoria não são repetidos pelo Gateway.
3. **Idempotência da emissão.** Um timeout não diz se o servidor gravou ou não. Por isso `EmitirIngressos` usa o
   `pedido_id` como chave: a transação começa com `INSERT INTO emissoes ... ON CONFLICT (pedido_id) DO NOTHING`.
   Se a linha já existe, devolve os ingressos daquele pedido sem baixar estoque. Se outra transação estiver
   emitindo o mesmo pedido, o `INSERT` espera por ela, então duas repetições simultâneas também não duplicam.
4. **Degradação controlada.** Esgotadas as tentativas (ou com o disjuntor aberto), o pedido continua `PENDENTE`
   e o Gateway responde **202 Accepted** em vez de erro. O frontend explica e a tela "Meus pedidos" se atualiza
   sozinha enquanto houver pendentes.
5. **Reprocessamento** (`pedidos-service/ReprocessadorDePedidos`). A cada 15 s busca pedidos `PENDENTE` com mais
   de 30 s (índice parcial `idx_pedidos_pendentes`) e chama `EmitirIngressos` de novo, com o mesmo `pedido_id`.
   As transições `PENDENTE → CONFIRMADO/FALHOU` têm `WHERE status = 'PENDENTE'`, então a requisição original e o
   reprocessador nunca fecham o mesmo pedido duas vezes. No Cloud Run o serviço roda com CPU sempre alocada
   (`--no-cpu-throttling`), para a tarefa continuar entre requisições. Como ele escala a zero, a tarefa só roda
   enquanto houver instância ativa; a tela "Meus pedidos" consulta o serviço enquanto houver pendentes.
6. **Plataforma.** O Cloud Run substitui instâncias que caem, escala por demanda e só manda tráfego para a revisão
   nova depois que ela sobe. Na parada (SIGTERM) os serviços marcam a checagem de saúde gRPC como encerrada,
   param o reprocessador e terminam as chamadas em andamento.

`FALHA_SIMULADA_PERCENTUAL` (interceptor `FalhaSimulada`, em todos os serviços gRPC) recusa a porcentagem
indicada das chamadas com `UNAVAILABLE`, para demonstrar tudo isso sem derrubar o serviço de verdade. A checagem
de saúde nunca é afetada.

## Implantação

- **Imagens.** Um Dockerfile multi-stage por componente. Estágio de build igual nos quatro Java: no Cloud Build,
  as imagens são construídas em sequência e o Maven roda uma vez. Execução em JRE 21 Alpine, sem root.
- **gRPC no Cloud Run.** Serviços implantados com `--use-http2`: o Google termina o TLS na porta 443 e entrega
  HTTP/2 sem TLS (h2c) na porta `$PORT` do contêiner. O cliente (`CanalGrpc`) usa TLS quando o endereço é
  `https://...` ou termina em `:443`, e texto puro no compose.
- **Banco.** Conector oficial do Cloud SQL (`postgres-socket-factory`): autentica com a conta de serviço do Cloud
  Run e criptografa a conexão; a instância não precisa de IP liberado. Pool de 2 conexões por instância e de 0 a 3
  instâncias por serviço (3 x 3 x 2 = 18), dentro do limite de 25 conexões do `db-f1-micro`.
- **Acesso.** Só o frontend e o Gateway são públicos. Os três serviços gRPC são implantados com
  `--no-allow-unauthenticated`: o Cloud Run responde 403 a quem não traz um token de identidade do Google, e só
  a conta de serviço `ticket-wizard-run` tem `roles/run.invoker` neles. O `CanalGrpc` anexa o token (audiência =
  URL do serviço de destino, obtido do servidor de metadados e guardado por 50 min) a toda chamada em canal TLS;
  no compose (texto puro) não há token. O Gateway segue público porque o nginx não assina tokens do Google.
- **Frontend.** nginx faz o proxy de `/api/*` para a URL do Gateway (mesma origem para o navegador, sem CORS).
  `PORT` e `GATEWAY_URL` entram pelo `envsubst` da imagem oficial.
- **Configuração.** Só por variáveis de ambiente, editáveis no console do Cloud Run; os segredos vêm do
  Secret Manager.

## Contratos

`contratos-grpc/src/main/proto/`

| Arquivo           | Serviço          | RPCs                                                                         |
|-------------------|------------------|------------------------------------------------------------------------------|
| `usuarios.proto`  | `UsuarioService` | `Cadastrar`, `Autenticar`                                                    |
| `ingressos.proto` | `IngressoService`| `CadastrarCategoriaIngresso`, `ListarCategorias`, `EmitirIngressos`, `ListarIngressos` |
| `pedidos.proto`   | `PedidoService`  | `RealizarPedido`, `ListarPedidos`                                            |

Todos os RPCs são unários. As classes Java são geradas em `contratos-grpc/target/generated-sources/protobuf/`
durante o build e **não** são copiadas para `src/`.

## Fluxo: comprar ingressos

1. O navegador envia `POST /api/pedidos` com `{categoriaId, quantidade}` e o Bearer token.
2. O `FiltroJwt` valida o token e guarda o usuário no request; os DTOs são validados (400 se inválidos).
3. `PedidosClient` converte o DTO em `RealizarPedidoRequest` (Protobuf) e chama `pedidos-service` por gRPC.
4. O `pedidos-service` grava o pedido `PENDENTE` em `pedidos_db` e chama `ingressos-service.EmitirIngressos`
   com o `pedido_id` (disjuntor + até 3 tentativas).
5. O `ingressos-service`, numa transação em `ingressos_db`, reserva a emissão do pedido, baixa o estoque e
   insere os ingressos.
6. O `pedidos-service` grava `CONFIRMADO` com os ids dos ingressos e responde.
7. O Gateway converte a resposta Protobuf em JSON e devolve **201**. Se o `ingressos-service` não respondeu,
   devolve **202** com o pedido `PENDENTE`, que o reprocessador conclui depois. Erros de negócio viram o HTTP
   equivalente (409 estoque, 404 categoria).

## Esquema dos bancos

```sql
-- usuarios_db
usuarios(id uuid PK, nome, email UNIQUE, senha_hash, papel CHECK IN ('COMPRADOR','ORGANIZADOR'), criado_em)

-- ingressos_db
categorias(id uuid PK, evento_id, nome, preco_centavos CHECK > 0, quantidade_total,
           quantidade_disponivel CHECK entre 0 e total, criado_por, criado_em, UNIQUE (evento_id, nome))
ingressos(id uuid PK, categoria_id FK, usuario_id, pedido_id, emitido_em)
emissoes(pedido_id uuid PK, categoria_id FK, quantidade, valor_total_centavos, emitido_em)  -- idempotência (V2)

-- pedidos_db
pedidos(id uuid PK, usuario_id, categoria_id, evento_id, nome_categoria, quantidade,
        valor_total_centavos, status CHECK IN ('PENDENTE','CONFIRMADO','FALHOU'), motivo_falha, criado_em)
pedido_ingressos(pedido_id FK, ingresso_id, PK (pedido_id, ingresso_id))
-- índice parcial idx_pedidos_pendentes (criado_em) WHERE status = 'PENDENTE'  (V2)
```

`pedidos` guarda `evento_id` e `nome_categoria` copiados na compra, porque o dono desses dados é o
`ingressos-service`.

## Portas

| Serviço             | Cloud Run (externo)       | Contêiner          | Docker Compose                      |
|---------------------|---------------------------|--------------------|-------------------------------------|
| `frontend` (nginx)  | HTTPS 443                 | `$PORT` (8080)     | `80` no host                        |
| `api-gateway`       | HTTPS 443                 | `$PORT` (8080)     | `8080` no host                      |
| `ingressos-service` | HTTPS 443 (gRPC, HTTP/2)  | `$PORT` (8080)     | `50051`, rede interna               |
| `pedidos-service`   | HTTPS 443 (gRPC, HTTP/2)  | `$PORT` (8080)     | `50052`, rede interna               |
| `usuarios-service`  | HTTPS 443 (gRPC, HTTP/2)  | `$PORT` (8080)     | `50053`, rede interna               |
| PostgreSQL          | Cloud SQL (conector)      | —                  | `5432` interna; `127.0.0.1:5433`    |
