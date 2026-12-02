package br.com.ticket.wizard.pedidos;

import br.com.ticket.wizard.base.Tempo;
import br.com.ticket.wizard.base.Transacao;
import br.com.ticket.wizard.base.Validacao;
import br.com.ticket.wizard.grpc.pedidos.ListarPedidosRequest;
import br.com.ticket.wizard.grpc.pedidos.ListarPedidosResponse;
import br.com.ticket.wizard.grpc.pedidos.PedidoServiceGrpc;
import br.com.ticket.wizard.grpc.pedidos.RealizarPedidoRequest;
import br.com.ticket.wizard.grpc.pedidos.StatusPedido;
import io.grpc.stub.StreamObserver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.util.List;
import java.util.UUID;

public class PedidoServiceImpl extends PedidoServiceGrpc.PedidoServiceImplBase {

    private static final Logger LOG = LoggerFactory.getLogger(PedidoServiceImpl.class);

    private final DataSource dataSource;
    private final PedidoRepositorio pedidos;
    private final ProcessadorDePedidos processador;

    public PedidoServiceImpl(DataSource dataSource, PedidoRepositorio pedidos, ProcessadorDePedidos processador) {
        this.dataSource = dataSource;
        this.pedidos = pedidos;
        this.processador = processador;
    }

    @Override
    public void realizarPedido(RealizarPedidoRequest request,
                               StreamObserver<br.com.ticket.wizard.grpc.pedidos.Pedido> responseObserver) {
        UUID usuarioId = Validacao.uuid("usuario_id", request.getUsuarioId());
        UUID categoriaId = Validacao.uuid("categoria_id", request.getCategoriaId());
        int quantidade = Validacao.quantidadeDoPedido(request.getQuantidade());
        UUID pedidoId = UUID.randomUUID();

        // 1. Registra o pedido como PENDENTE, em transação própria já confirmada. Não há
        //    transação distribuída entre os dois bancos: se o ingressos-service não responder,
        //    o pedido continua guardado como PENDENTE e o ReprocessadorDePedidos o conclui depois.
        Pedido pendente = Transacao.executar(dataSource, conexao -> {
            pedidos.inserirPendente(conexao, pedidoId, usuarioId, categoriaId, quantidade);
            return pedidos.buscar(conexao, pedidoId).orElseThrow();
        });
        LOG.info("Pedido {} registrado como PENDENTE: categoria={}, quantidade={}", pedidoId, categoriaId, quantidade);

        // 2. Emite os ingressos (com retentativas). CONFIRMADO, PENDENTE ou erro de negócio.
        Pedido resultado = processador.processar(pendente, true);

        responseObserver.onNext(paraProto(resultado));
        responseObserver.onCompleted();
    }

    @Override
    public void listarPedidos(ListarPedidosRequest request, StreamObserver<ListarPedidosResponse> responseObserver) {
        UUID usuarioId = Validacao.uuid("usuario_id", request.getUsuarioId());
        List<Pedido> lista = Transacao.executar(dataSource, conexao -> pedidos.listarPorUsuario(conexao, usuarioId));

        ListarPedidosResponse.Builder resposta = ListarPedidosResponse.newBuilder();
        lista.forEach(pedido -> resposta.addPedidos(paraProto(pedido)));
        responseObserver.onNext(resposta.build());
        responseObserver.onCompleted();
    }

    private static br.com.ticket.wizard.grpc.pedidos.Pedido paraProto(Pedido pedido) {
        return br.com.ticket.wizard.grpc.pedidos.Pedido.newBuilder()
                .setId(pedido.id().toString())
                .setUsuarioId(pedido.usuarioId().toString())
                .setCategoriaId(pedido.categoriaId().toString())
                .setEventoId(pedido.eventoId() == null ? "" : pedido.eventoId())
                .setNomeCategoria(pedido.nomeCategoria() == null ? "" : pedido.nomeCategoria())
                .setQuantidade(pedido.quantidade())
                .setValorTotalCentavos(pedido.valorTotalCentavos())
                .setStatus(StatusPedido.valueOf(pedido.status()))
                .setMotivoFalha(pedido.motivoFalha() == null ? "" : pedido.motivoFalha())
                .addAllIngressoIds(pedido.ingressoIds().stream().map(UUID::toString).toList())
                .setCriadoEm(Tempo.paraTimestamp(pedido.criadoEm()))
                .build();
    }
}
