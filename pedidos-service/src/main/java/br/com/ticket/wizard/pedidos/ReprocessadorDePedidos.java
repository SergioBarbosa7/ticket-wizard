package br.com.ticket.wizard.pedidos;

import br.com.ticket.wizard.base.Transacao;
import io.grpc.StatusRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

// Tarefa em segundo plano que conclui os pedidos que ficaram PENDENTES porque o
// ingressos-service estava fora do ar na hora da compra. Quando o serviço volta, o
// pedido vira CONFIRMADO (ou FALHOU, se o estoque acabou nesse meio tempo) sem que o
// usuário precise comprar de novo.
//
// No Cloud Run, o pedidos-service roda com CPU sempre alocada e uma instância mínima
// para que esta tarefa continue rodando entre as requisições.
public class ReprocessadorDePedidos {

    private static final Logger LOG = LoggerFactory.getLogger(ReprocessadorDePedidos.class);

    private static final int LOTE = 20;

    private final DataSource dataSource;
    private final PedidoRepositorio pedidos;
    private final ProcessadorDePedidos processador;
    private final int idadeMinimaSegundos;
    private final ScheduledExecutorService agendador = Executors.newSingleThreadScheduledExecutor(tarefa -> {
        Thread thread = new Thread(tarefa, "reprocessador-de-pedidos");
        thread.setDaemon(true);
        return thread;
    });

    // idadeMinimaSegundos evita pegar um pedido que ainda está sendo processado pela
    // requisição original (que pode estar no meio das retentativas).
    public ReprocessadorDePedidos(DataSource dataSource, PedidoRepositorio pedidos,
                                  ProcessadorDePedidos processador, int idadeMinimaSegundos) {
        this.dataSource = dataSource;
        this.pedidos = pedidos;
        this.processador = processador;
        this.idadeMinimaSegundos = idadeMinimaSegundos;
    }

    public void iniciar(int intervaloSegundos) {
        agendador.scheduleWithFixedDelay(this::executarUmaVez, intervaloSegundos, intervaloSegundos, TimeUnit.SECONDS);
        LOG.info("Reprocessador de pedidos PENDENTES ativo: a cada {}s, pedidos com mais de {}s",
                 intervaloSegundos, idadeMinimaSegundos);
    }

    public void parar() {
        agendador.shutdownNow();
    }

    void executarUmaVez() {
        try {
            List<Pedido> pendentes = Transacao.executar(dataSource,
                    conexao -> pedidos.listarPendentes(conexao, idadeMinimaSegundos, LOTE));
            if (pendentes.isEmpty()) {
                return;
            }
            LOG.info("Reprocessando {} pedido(s) PENDENTE(s)", pendentes.size());
            for (Pedido pedido : pendentes) {
                try {
                    Pedido resultado = processador.processar(pedido, false);
                    if ("PENDENTE".equals(resultado.status())) {
                        // O ingressos-service continua fora: não adianta insistir neste ciclo.
                        break;
                    }
                } catch (StatusRuntimeException erro) {
                    // Recusa de negócio: o processador já marcou o pedido como FALHOU.
                    LOG.debug("Pedido {} encerrado no reprocessamento: {}", pedido.id(), erro.getStatus());
                }
            }
        } catch (RuntimeException erro) {
            // Uma exceção aqui cancelaria o agendamento: registra e segue para o próximo ciclo.
            LOG.error("Falha no ciclo de reprocessamento", erro);
        }
    }
}
