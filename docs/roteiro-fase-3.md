# Roteiro de apresentação — Fase 3 (15 minutos)

Passar de 15 minutos zera a nota de apresentação: o roteiro soma **13min30** e deixa 1min30 de folga.

## Antes de começar (no laboratório, antes da vez do grupo)

- [ ] `./infra/gcp/urls.sh` no Cloud Shell: todos os serviços respondendo.
- [ ] `./infra/gcp/04-simular-falha.sh 0` já aplicado (estado normal) e nenhum pedido PENDENTE sobrando.
- [ ] Frontend aberto e **já logado** como comprador numa aba anônima; organizador em outra.
      Ter uma categoria com estoque (ex.: `show-03-12`, Pista, R$ 100,00, 50 ingressos).
- [ ] Abas abertas no console do GCP, nesta ordem:
  1. Cloud Run (lista dos 5 serviços com as URLs)
  2. Artifact Registry → `ticket-wizard` (as 5 imagens e os tamanhos)
  3. Cloud Run → `pedidos-service` → Editar → Variáveis e secrets
  4. Cloud SQL → `ticket-wizard-db` → Cloud SQL Studio, banco `pedidos_db`, com a consulta pronta
  5. Cloud Logging → Explorador de registros com o filtro abaixo
  6. Compute Engine → Instâncias de VM (vazio)
- [ ] Cloud Shell aberto na raiz do repositório, fonte grande.
- [ ] Slide/PDF com o diagrama da arquitetura (página 2 do relatório).

Filtro do Cloud Logging:

```text
resource.type="cloud_run_revision"
("tentativa" OR "Disjuntor" OR "PENDENTE" OR "CONFIRMADO" OR "Reprocessando" OR "Falha simulada")
```

Consulta no Cloud SQL Studio:

```sql
select left(id::text, 8) as pedido, status, quantidade, valor_total_centavos, criado_em
from pedidos order by criado_em desc limit 8;
```

## Tempo e divisão

| Bloco | Tempo | Quem |
|---|---|---|
| 1. Problema e solução | 1min | Sérgio |
| 2. Arquitetura no GCP | 2min | Guilherme |
| 3. Fluxo de ponta a ponta e persistência | 2min30 | Sérgio |
| 4. Contêineres e configuração (e dispara a falha) | 2min | Guilherme |
| 5. Tolerância a falhas ao vivo | 3min30 | Sérgio e Guilherme |
| 6. Logs, sem VMs e fechamento | 2min30 | Guilherme e Sérgio |

---

## 1. Problema e solução — 1min · Sérgio

> O Ticket Wizard vende ingressos: organizadores cadastram categorias com preço e estoque e
> compradores fazem pedidos. O ponto sensível é o estoque: não pode vender ingresso a mais e
> não pode perder pedido quando uma parte do sistema cai. Nesta fase o sistema saiu das VMs:
> tudo roda em serviços gerenciados do Google Cloud.

## 2. Arquitetura no GCP — 2min · Guilherme

**Ação:** diagrama da arquitetura.

> O navegador acessa o frontend, um nginx no Cloud Run. Ele repassa `/api` para o API Gateway,
> em Spring Boot, também no Cloud Run. O Gateway valida o JWT e fala gRPC com três
> microsserviços: usuários, pedidos e ingressos. O pedidos chama o ingressos por gRPC para
> emitir. Cada serviço tem o seu banco numa instância Cloud SQL de PostgreSQL 16.
> As imagens ficam no Artifact Registry, os segredos no Secret Manager e os logs no Cloud Logging.

**Ação:** aba do Cloud Run com os 5 serviços.

> São cinco serviços, cada um com URL HTTPS própria e certificado gerenciado pelo Google. Até o
> gRPC passa por HTTPS: o Cloud Run entrega HTTP/2 ao contêiner.

## 3. Fluxo de ponta a ponta — 2min30 · Sérgio

**Ação:** no frontend (organizador), cadastrar uma categoria nova. No comprador, comprar 2 ingressos.

> O pedido passou pelo frontend, pelo Gateway, pelo pedidos-service e pelo ingressos-service,
> que baixou o estoque. Voltou CONFIRMADO, com os dois ingressos.

**Ação:** Cloud SQL Studio, rodar a consulta.

> Aqui está o pedido gravado no Cloud SQL: banco real, sem dados simulados. As tabelas foram
> criadas pelas migrações Flyway, que rodam quando o serviço sobe.

## 4. Contêineres e configuração — 2min · Guilherme

**Ação:** no Cloud Shell, **disparar a falha agora** (a nova revisão leva uns 30 s para subir):

```bash
./infra/gcp/04-simular-falha.sh 100
```

> Enquanto isso, os contêineres.

**Ação:** mostrar `pedidos-service/Dockerfile` no editor ou no GitHub.

> Cada componente tem um Dockerfile multi-stage. O primeiro estágio compila com Maven; a imagem
> final só tem o JRE 21 em Alpine e o jar, sem compilador nem código-fonte, rodando sem root.
> As dependências ficam numa camada separada do código, então uma mudança no código só reenvia
> alguns KB. O Cloud Build constrói as cinco imagens e publica no Artifact Registry.

**Ação:** aba do Artifact Registry (tamanhos), depois Variáveis e secrets do `pedidos-service`.

> A configuração é toda por variável de ambiente, aqui no painel: a instância do Cloud SQL, o
> endereço do ingressos-service, e a senha do banco, que vem do Secret Manager.

## 5. Tolerância a falhas ao vivo — 3min30 · Sérgio e Guilherme

**Sérgio** — **Ação:** comprar 1 ingresso no frontend.

> Acabamos de "derrubar" o ingressos-service: ele recusa todas as chamadas. Mesmo assim a compra
> não deu erro: o pedido foi aceito como **pendente**. O catálogo mostra que o serviço está
> indisponível, em vez de travar.

**Guilherme** — **Ação:** Cloud Logging (atualizar).

> O pedidos-service tentou três vezes, com espera crescente: tentativa 1, tentativa 2. Depois de
> três pedidos sem resposta, o disjuntor abriu: as próximas chamadas falham na hora, sem esperar
> timeout, e o serviço que está voltando não é sobrecarregado.

**Ação:** no Cloud Shell:

```bash
./infra/gcp/04-simular-falha.sh 0
```

> Agora o serviço volta. Um ponto importante: repetir uma compra é perigoso, porque o primeiro
> envio pode ter chegado. Por isso a emissão é idempotente: o ingressos-service guarda o ID do
> pedido e, se receber de novo, devolve os mesmos ingressos sem baixar o estoque outra vez.

**Sérgio** — **Ação:** aba "Meus pedidos" (ela se atualiza sozinha).

> Um reprocessador no pedidos-service tenta os pendentes a cada 15 segundos. O pedido virou
> **Confirmado** sem o usuário fazer nada.

**Ação:** Cloud Logging: `Reprocessando`, `Disjuntor ... FECHADO`, `CONFIRMADO`.

## 6. Logs, sem VMs e fechamento — 2min30 · Guilherme e Sérgio

**Guilherme** — **Ação:** aba do Compute Engine.

> A lista de VMs está vazia: a VM das primeiras aulas foi excluída. Tudo é gerenciado: o Cloud Run
> escala e reinicia os contêineres, o Cloud SQL cuida do banco e dos backups.

**Sérgio:**

> Resumindo: cinco contêineres no Cloud Run, banco no Cloud SQL, imagens no Artifact Registry e
> configuração no painel. Para falhas: prazo em toda chamada, retentativas com backoff, emissão
> idempotente, disjuntor, pedido pendente em vez de erro e reprocessamento automático.
> O código, os Dockerfiles, os scripts de build e deploy e as migrações estão no GitHub.

---

## Se algo der errado

| Sintoma | O que fazer |
|---|---|
| A revisão nova ainda não subiu no bloco 5 | Mostrar os logs da compra anterior; repetir a compra em 10 s |
| A compra deu CONFIRMADO mesmo com falha 100 | A revisão antiga ainda atendia: aguarde o `04-simular-falha.sh` terminar e compre de novo |
| Pedido demora a confirmar | O disjuntor fica aberto por até 20 s e o reprocessador roda a cada 15 s: esperar até ~40 s |
| Gateway lento na primeira chamada | Partida a frio; os serviços têm 1 instância mínima, mas o frontend não: abrir a página antes |
| Erro 503 no cadastro durante a falha | Esperado: escrita sem idempotência não é repetida automaticamente |
