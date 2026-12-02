package br.com.ticket.wizard.base;

import io.grpc.BindableService;
import io.grpc.Server;
import io.grpc.ServerBuilder;
import io.grpc.protobuf.services.HealthStatusManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

public final class ServidorGrpc {

    private static final Logger LOG = LoggerFactory.getLogger(ServidorGrpc.class);

    private ServidorGrpc() {
    }

    // Porta: PORT (definida pelo Cloud Run) > GRPC_PORT (docker compose) > porta padrão do serviço.
    public static int porta(int padrao) {
        return Ambiente.inteiro("PORT", Ambiente.inteiro("GRPC_PORT", padrao));
    }

    public static void executar(String nome, int porta, BindableService... servicos)
            throws IOException, InterruptedException {
        executar(nome, porta, () -> { }, servicos);
    }

    // aoEncerrar roda no SIGTERM, antes de o servidor parar (o Cloud Run dá 10s).
    public static void executar(String nome, int porta, Runnable aoEncerrar, BindableService... servicos)
            throws IOException, InterruptedException {
        HealthStatusManager saude = new HealthStatusManager();
        // A ordem dos interceptadores é inversa à de execução: a falha simulada roda primeiro.
        ServerBuilder<?> builder = ServerBuilder.forPort(porta)
                                                .intercept(new TratadorDeExcecoes())
                                                .intercept(FalhaSimulada.doAmbiente())
                                                .addService(saude.getHealthService());
        for (BindableService servico : servicos) {
            builder.addService(servico);
        }
        Server servidor = builder.build().start();
        LOG.info("{} gRPC iniciado na porta {}", nome, porta);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            LOG.info("{} recebeu sinal de parada, encerrando", nome);
            saude.enterTerminalState();
            aoEncerrar.run();
            servidor.shutdown();
            try {
                servidor.awaitTermination(8, TimeUnit.SECONDS);
            } catch (InterruptedException erro) {
                Thread.currentThread().interrupt();
            }
        }));

        servidor.awaitTermination();
    }
}
