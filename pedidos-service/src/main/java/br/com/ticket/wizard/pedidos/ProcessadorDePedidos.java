package br.com.ticket.wizard.pedidos;

import br.com.ticket.wizard.base.Transacao;
import br.com.ticket.wizard.cliente.ChamadaResiliente;
import br.com.ticket.wizard.grpc.ingressos.EmitirIngressosRequest;
import br.com.ticket.wizard.grpc.ingressos.EmitirIngressosResponse;
import br.com.ticket.wizard.grpc.ingressos.IngressoServiceGrpc;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

// Leva um pedido PENDENTE ao seu estado final chamando o ingressos-service.
// Usado na hora da compra e pelo ReprocessadorDePedidos.
//
// A chamada EmitirIngressos é idempotente pelo pedido_id (o ingressos-service guarda
// a emissão de cada pedido), então repetir a chamada nunca vende ingresso a mais.
public class ProcessadorDePedidos {

    private static final Logger LOG = LoggerFactory.getLogger(ProcessadorDePedidos.class);

    private static final long PRAZO_POR_TENTATIVA_SEGUNDOS = 5;

    // Erros em que o ingressos-service recusou o pedido de forma definitiva: nada foi emitido.
    private static final Set<Status.Code> RECUSAS_DE_NEGOCIO = Set.of(
            Status.Code.INVALID_ARGUMENT, Status.Code.NOT_FOUND, Status.Code.FAILED_PRECONDITION);

    private final DataSource dataSource;
    private final PedidoRepositorio pedidos;
    private final IngressoServiceGrpc.IngressoServiceBlockingStub ingressos;
    private final ChamadaResiliente chamadaIngressos;

    public ProcessadorDePedidos(DataSource dataSource, PedidoRepositorio pedidos,
                                IngressoServiceGrpc.IngressoServiceBlockingStub ingressos,
                                ChamadaResiliente chamadaIngressos) {
        this.dataSource = dataSource;
        this.pedidos = pedidos;
        this.ingressos = ingressos;
        this.chamadaIngressos = chamadaIngressos;
    }

    // Devolve o pedido CONFIRMADO ou, se o ingressos-service estiver fora do ar, PENDENTE.
    // Recusa de negócio (esgotado, categoria inexistente) marca FALHOU e é relançada.
    public Pedido processar(Pedido pedido, boolean comRetentativas) {
        EmitirIngressosRequest requisicao = EmitirIngressosRequest.newBuilder()
                                                                  .setCategoriaId(pedido.categoriaId().toString())
                                                                  .setUsuarioId(pedido.usuarioId().toString())
                                                                  .setQuantidade(pedido.quantidade())
                                                                  .setPedidoId(pedido.id().toString())
                                                                  .build();
        EmitirIngressosResponse emissao;
        try {
            emissao = comRetentativas
                      ? chamadaIngressos.comRetentativas("EmitirIngressos", () -> emitir(requisicao))
                      : chamadaIngressos.semRetentativas("EmitirIngressos", () -> emitir(requisicao));
        } catch (StatusRuntimeException erro) {
            Status status = erro.getStatus();
            if (RECUSAS_DE_NEGOCIO.contains(status.getCode())) {
                String motivo = status.getDescription() == null ? status.getCode().name() : status.getDescription();
                Transacao.executar(dataSource, conexao -> pedidos.falhar(conexao, pedido.id(), motivo));
                LOG.info("Pedido {} FALHOU: recusado pelo ingressos-service: {}", pedido.id(), motivo);
                throw erro;
            }
            if (ChamadaResiliente.falhaDeInfraestrutura(erro)) {
                // Sem resposta definitiva: o pedido continua PENDENTE e o reprocessador
                // tenta de novo mais tarde, com o mesmo pedido_id.
                LOG.warn("Pedido {} continua PENDENTE: ingressos-service indisponível ({})",
                         pedido.id(), status.getCode());
                return pedido;
            }
            throw erro;
        }

        List<UUID> ingressoIds = emissao.getIngressoIdsList().stream().map(UUID::fromString).toList();
        Pedido confirmado = Transacao.executar(dataSource, conexao -> {
            pedidos.confirmar(conexao, pedido.id(), emissao.getCategoria().getEventoId(),
                              emissao.getCategoria().getNome(), emissao.getValorTotalCentavos(), ingressoIds);
            return pedidos.buscar(conexao, pedido.id()).orElseThrow();
        });
        LOG.info("Pedido {} CONFIRMADO: {} ingresso(s), total {}c", pedido.id(), pedido.quantidade(),
                 confirmado.valorTotalCentavos());
        return confirmado;
    }

    private EmitirIngressosResponse emitir(EmitirIngressosRequest requisicao) {
        return ingressos.withDeadlineAfter(PRAZO_POR_TENTATIVA_SEGUNDOS, TimeUnit.SECONDS)
                        .emitirIngressos(requisicao);
    }
}
