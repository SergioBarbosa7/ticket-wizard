-- O reprocessador procura periodicamente os pedidos PENDENTES mais antigos.
-- Índice parcial: só guarda as linhas pendentes, que são poucas.
CREATE INDEX idx_pedidos_pendentes ON pedidos (criado_em) WHERE status = 'PENDENTE';
