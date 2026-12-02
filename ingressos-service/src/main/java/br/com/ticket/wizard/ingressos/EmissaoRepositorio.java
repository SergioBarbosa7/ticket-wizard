package br.com.ticket.wizard.ingressos;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

public class EmissaoRepositorio {

    public record Emissao(UUID pedidoId, UUID categoriaId, int quantidade, long valorTotalCentavos) {
    }

    // Reserva a emissão do pedido. Devolve false se o pedido já foi emitido antes.
    // Se outra transação estiver emitindo o mesmo pedido agora, o INSERT espera por ela:
    // se ela confirmar, aqui dá conflito (false); se ela desfizer, a reserva é nossa.
    public boolean reservar(Connection conexao, UUID pedidoId, UUID categoriaId, int quantidade)
            throws SQLException {
        String sql = "INSERT INTO emissoes (pedido_id, categoria_id, quantidade) VALUES (?, ?, ?) "
                     + "ON CONFLICT (pedido_id) DO NOTHING";
        try (PreparedStatement ps = conexao.prepareStatement(sql)) {
            ps.setObject(1, pedidoId);
            ps.setObject(2, categoriaId);
            ps.setInt(3, quantidade);
            return ps.executeUpdate() == 1;
        }
    }

    public void registrarValor(Connection conexao, UUID pedidoId, long valorTotalCentavos) throws SQLException {
        try (PreparedStatement ps = conexao.prepareStatement(
                "UPDATE emissoes SET valor_total_centavos = ? WHERE pedido_id = ?")) {
            ps.setLong(1, valorTotalCentavos);
            ps.setObject(2, pedidoId);
            ps.executeUpdate();
        }
    }

    public Optional<Emissao> buscar(Connection conexao, UUID pedidoId) throws SQLException {
        try (PreparedStatement ps = conexao.prepareStatement(
                "SELECT pedido_id, categoria_id, quantidade, valor_total_centavos FROM emissoes WHERE pedido_id = ?")) {
            ps.setObject(1, pedidoId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next()
                       ? Optional.of(new Emissao(rs.getObject("pedido_id", UUID.class),
                                                 rs.getObject("categoria_id", UUID.class),
                                                 rs.getInt("quantidade"),
                                                 rs.getLong("valor_total_centavos")))
                       : Optional.empty();
            }
        }
    }
}
