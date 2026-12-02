package br.com.ticket.wizard.gateway.clientes;

import br.com.ticket.wizard.gateway.web.dto.PedidoDto;
import br.com.ticket.wizard.gateway.web.dto.PedidoRequest;
import br.com.ticket.wizard.grpc.pedidos.ListarPedidosRequest;
import br.com.ticket.wizard.grpc.pedidos.PedidoServiceGrpc;
import br.com.ticket.wizard.grpc.pedidos.RealizarPedidoRequest;
import br.com.ticket.wizard.cliente.ChamadaResiliente;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

@Component
public class PedidosClient {

    private static final Logger LOG = LoggerFactory.getLogger(PedidosClient.class);

    private final PedidoServiceGrpc.PedidoServiceBlockingStub stub;
    private final ChamadaResiliente resiliencia;

    public PedidosClient(PedidoServiceGrpc.PedidoServiceBlockingStub stub,
                         @Qualifier("resilienciaPedidos") ChamadaResiliente resiliencia) {
        this.stub = stub;
        this.resiliencia = resiliencia;
    }

    public PedidoDto realizar(PedidoRequest dados, UUID usuarioId) {
        LOG.info("gRPC -> pedidos-service.RealizarPedido");
        var requisicao = RealizarPedidoRequest.newBuilder()
                                              .setUsuarioId(usuarioId.toString())
                                              .setCategoriaId(dados.categoriaId().toString())
                                              .setQuantidade(dados.quantidade())
                                              .build();
        // Sem retentativa aqui: repetir criaria um segundo pedido. Quem repete é o
        // pedidos-service, na chamada ao ingressos-service, que é idempotente pelo pedido_id.
        return PedidoDto.de(resiliencia.semRetentativas("RealizarPedido", () -> stub.realizarPedido(requisicao)));
    }

    public List<PedidoDto> listar(UUID usuarioId) {
        LOG.info("gRPC -> pedidos-service.ListarPedidos");
        var requisicao = ListarPedidosRequest.newBuilder().setUsuarioId(usuarioId.toString()).build();
        var resposta = resiliencia.comRetentativas("ListarPedidos", () -> stub.listarPedidos(requisicao));
        return resposta.getPedidosList().stream().map(PedidoDto::de).toList();
    }
}
