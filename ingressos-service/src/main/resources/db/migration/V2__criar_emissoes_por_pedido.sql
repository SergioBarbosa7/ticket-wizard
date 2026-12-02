-- Chave de idempotência da emissão: cada pedido emite ingressos no máximo UMA vez.
-- O pedidos-service repete a chamada EmitirIngressos quando não recebe resposta
-- (retentativa automática ou reprocessamento de pedidos PENDENTES). Se a primeira
-- chamada chegou a ser gravada, a repetição devolve os mesmos ingressos em vez de
-- baixar o estoque de novo.
CREATE TABLE emissoes (
    pedido_id            UUID PRIMARY KEY,
    categoria_id         UUID        NOT NULL REFERENCES categorias (id),
    quantidade           INTEGER     NOT NULL CHECK (quantidade > 0),
    valor_total_centavos BIGINT      NOT NULL DEFAULT 0,
    emitido_em           TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_ingressos_pedido ON ingressos (pedido_id);
