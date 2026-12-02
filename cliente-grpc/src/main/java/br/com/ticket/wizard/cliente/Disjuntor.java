package br.com.ticket.wizard.cliente;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

// Disjuntor (circuit breaker) por serviço de destino.
//
//   FECHADO     -> chamadas passam. Depois de N falhas de infraestrutura seguidas, abre.
//   ABERTO      -> chamadas falham na hora, sem rede, durante o tempo de espera.
//   MEIO_ABERTO -> passado o tempo, deixa UMA chamada de teste passar. Sucesso fecha;
//                  falha abre de novo.
//
// Assim, quando um microsserviço cai, quem chama para de esperar timeouts e de gastar
// retentativas, e o serviço que está voltando não é inundado de requisições.
public class Disjuntor {

    private static final Logger LOG = LoggerFactory.getLogger(Disjuntor.class);

    public enum Estado { FECHADO, ABERTO, MEIO_ABERTO }

    private final String servico;
    private final int falhasParaAbrir;
    private final Duration tempoAberto;
    private final Clock relogio;

    private Estado estado = Estado.FECHADO;
    private int falhasSeguidas;
    private Instant abertoAte = Instant.MIN;
    private boolean testeEmAndamento;

    public Disjuntor(String servico, int falhasParaAbrir, Duration tempoAberto) {
        this(servico, falhasParaAbrir, tempoAberto, Clock.systemUTC());
    }

    Disjuntor(String servico, int falhasParaAbrir, Duration tempoAberto, Clock relogio) {
        this.servico = servico;
        this.falhasParaAbrir = falhasParaAbrir;
        this.tempoAberto = tempoAberto;
        this.relogio = relogio;
    }

    // true se a chamada pode seguir para a rede.
    public synchronized boolean permitir() {
        if (estado == Estado.ABERTO && !relogio.instant().isBefore(abertoAte)) {
            estado = Estado.MEIO_ABERTO;
            testeEmAndamento = false;
            LOG.info("Disjuntor de {} MEIO_ABERTO: liberando uma chamada de teste", servico);
        }
        return switch (estado) {
            case FECHADO -> true;
            case ABERTO -> false;
            case MEIO_ABERTO -> {
                if (testeEmAndamento) {
                    yield false;
                }
                testeEmAndamento = true;
                yield true;
            }
        };
    }

    public synchronized void registrarSucesso() {
        if (estado != Estado.FECHADO) {
            LOG.info("Disjuntor de {} FECHADO: serviço respondeu de novo", servico);
        }
        estado = Estado.FECHADO;
        falhasSeguidas = 0;
        testeEmAndamento = false;
    }

    public synchronized void registrarFalha() {
        falhasSeguidas++;
        if (estado == Estado.MEIO_ABERTO || falhasSeguidas >= falhasParaAbrir) {
            if (estado != Estado.ABERTO) {
                LOG.warn("Disjuntor de {} ABERTO por {}s após {} falha(s) seguida(s)",
                         servico, tempoAberto.toSeconds(), falhasSeguidas);
            }
            estado = Estado.ABERTO;
            abertoAte = relogio.instant().plus(tempoAberto);
            testeEmAndamento = false;
        }
    }

    public synchronized Estado estado() {
        return estado;
    }

    public String servico() {
        return servico;
    }
}
