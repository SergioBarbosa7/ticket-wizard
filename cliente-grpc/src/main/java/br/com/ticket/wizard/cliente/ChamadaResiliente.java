package br.com.ticket.wizard.cliente;

import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

// Envolve as chamadas gRPC a UM serviço de destino com:
//   1. disjuntor: se o serviço está caído, falha na hora com UNAVAILABLE;
//   2. retentativas automáticas com backoff exponencial e jitter, só para falhas de
//      infraestrutura (UNAVAILABLE, DEADLINE_EXCEEDED). Erro de negócio (NOT_FOUND,
//      FAILED_PRECONDITION...) é resposta válida do serviço e volta na primeira vez.
//
// Só use comRetentativas() em operações idempotentes: repetir a chamada não pode
// duplicar efeito (leituras, ou escritas com chave de idempotência).
public class ChamadaResiliente {

    private static final Logger LOG = LoggerFactory.getLogger(ChamadaResiliente.class);

    private static final Set<Status.Code> FALHAS_DE_INFRAESTRUTURA =
            Set.of(Status.Code.UNAVAILABLE, Status.Code.DEADLINE_EXCEEDED);

    public record Politica(int tentativas, Duration esperaInicial, Duration esperaMaxima,
                           int falhasParaAbrir, Duration tempoAberto) {

        public static Politica padrao() {
            return new Politica(3, Duration.ofMillis(300), Duration.ofSeconds(2), 3, Duration.ofSeconds(20));
        }
    }

    private final String servico;
    private final Politica politica;
    private final Disjuntor disjuntor;

    public ChamadaResiliente(String servico, Politica politica) {
        this.servico = servico;
        this.politica = politica;
        this.disjuntor = new Disjuntor(servico, politica.falhasParaAbrir(), politica.tempoAberto());
    }

    public <T> T comRetentativas(String operacao, Supplier<T> chamada) {
        return executar(operacao, chamada, Math.max(1, politica.tentativas()));
    }

    public <T> T semRetentativas(String operacao, Supplier<T> chamada) {
        return executar(operacao, chamada, 1);
    }

    public Disjuntor disjuntor() {
        return disjuntor;
    }

    public static boolean falhaDeInfraestrutura(StatusRuntimeException erro) {
        return FALHAS_DE_INFRAESTRUTURA.contains(erro.getStatus().getCode());
    }

    private <T> T executar(String operacao, Supplier<T> chamada, int tentativas) {
        if (!disjuntor.permitir()) {
            LOG.warn("{}.{} recusada: disjuntor ABERTO, serviço considerado fora do ar", servico, operacao);
            throw Status.UNAVAILABLE.withDescription("O " + servico + " está indisponível (disjuntor aberto).")
                                    .asRuntimeException();
        }

        for (int tentativa = 1; ; tentativa++) {
            try {
                T resultado = chamada.get();
                disjuntor.registrarSucesso();
                if (tentativa > 1) {
                    LOG.info("{}.{} respondeu na tentativa {}/{}", servico, operacao, tentativa, tentativas);
                }
                return resultado;
            } catch (StatusRuntimeException erro) {
                if (!falhaDeInfraestrutura(erro)) {
                    // O serviço está de pé e respondeu (mesmo que com erro de negócio).
                    disjuntor.registrarSucesso();
                    throw erro;
                }
                if (tentativa >= tentativas) {
                    disjuntor.registrarFalha();
                    LOG.warn("{}.{} falhou após {} tentativa(s): {}", servico, operacao, tentativa, resumo(erro));
                    throw erro;
                }
                long espera = espera(tentativa);
                LOG.warn("{}.{} tentativa {}/{} falhou ({}); nova tentativa em {} ms",
                         servico, operacao, tentativa, tentativas, resumo(erro), espera);
                dormir(espera, erro);
            }
        }
    }

    // Backoff exponencial (inicial, 2x, 4x...) limitado ao máximo, com jitter entre 50% e
    // 100% do valor para que vários clientes não tentem de novo todos no mesmo instante.
    long espera(int tentativa) {
        long base = politica.esperaInicial().toMillis() << Math.min(tentativa - 1, 16);
        long limitada = Math.min(base, politica.esperaMaxima().toMillis());
        return ThreadLocalRandom.current().nextLong(limitada / 2, limitada + 1);
    }

    private static void dormir(long milissegundos, StatusRuntimeException erro) {
        try {
            Thread.sleep(milissegundos);
        } catch (InterruptedException interrupcao) {
            Thread.currentThread().interrupt();
            throw erro;
        }
    }

    private static String resumo(StatusRuntimeException erro) {
        Status status = erro.getStatus();
        return status.getDescription() == null ? status.getCode().name()
                                               : status.getCode() + " - " + status.getDescription();
    }
}
