package br.com.ticket.wizard.base;

import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.ThreadLocalRandom;

// Injeção de falhas para a demonstração de tolerância a falhas.
//
// FALHA_SIMULADA_PERCENTUAL (0 a 100, padrão 0) define quantas requisições o serviço
// recusa com UNAVAILABLE, como se estivesse fora do ar ou sobrecarregado:
//   0   -> comportamento normal;
//   50  -> falhas intermitentes: as retentativas de quem chama resolvem a maioria;
//   100 -> serviço "caído": o disjuntor de quem chama abre e os pedidos ficam PENDENTES
//          até o serviço voltar e o reprocessador concluí-los.
// No Cloud Run, basta editar a variável no console (gera uma nova revisão).
public class FalhaSimulada implements ServerInterceptor {

    private static final Logger LOG = LoggerFactory.getLogger(FalhaSimulada.class);

    private final int percentual;

    public FalhaSimulada(int percentual) {
        this.percentual = Math.max(0, Math.min(100, percentual));
        if (this.percentual > 0) {
            LOG.warn("FALHA SIMULADA ATIVA: {}% das chamadas serão recusadas com UNAVAILABLE", this.percentual);
        }
    }

    public static FalhaSimulada doAmbiente() {
        return new FalhaSimulada(Ambiente.inteiro("FALHA_SIMULADA_PERCENTUAL", 0));
    }

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> chamada,
                                                                 Metadata cabecalhos,
                                                                 ServerCallHandler<ReqT, RespT> proximo) {
        // A checagem de saúde nunca falha: senão o Cloud Run derrubaria a instância.
        boolean saude = chamada.getMethodDescriptor().getServiceName() != null
                        && chamada.getMethodDescriptor().getServiceName().startsWith("grpc.health");
        if (!saude && percentual > 0 && ThreadLocalRandom.current().nextInt(100) < percentual) {
            LOG.warn("Falha simulada em {}: respondendo UNAVAILABLE", chamada.getMethodDescriptor().getFullMethodName());
            chamada.close(Status.UNAVAILABLE.withDescription("Falha simulada."), new Metadata());
            return new ServerCall.Listener<>() {
            };
        }
        return proximo.startCall(chamada, cabecalhos);
    }
}
