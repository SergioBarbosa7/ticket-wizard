package br.com.ticket.wizard.cliente;

import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChamadaResilienteTest {

    private static final ChamadaResiliente.Politica RAPIDA =
            new ChamadaResiliente.Politica(3, Duration.ofMillis(2), Duration.ofMillis(5), 2, Duration.ofSeconds(30));

    @Test
    void repeteFalhaDeInfraestruturaAteDarCerto() {
        var chamada = new ChamadaResiliente("teste", RAPIDA);
        AtomicInteger vezes = new AtomicInteger();

        String resultado = chamada.comRetentativas("op", () -> {
            if (vezes.incrementAndGet() < 3) {
                throw Status.UNAVAILABLE.asRuntimeException();
            }
            return "ok";
        });

        assertEquals("ok", resultado);
        assertEquals(3, vezes.get());
        assertEquals(Disjuntor.Estado.FECHADO, chamada.disjuntor().estado());
    }

    @Test
    void naoRepeteErroDeNegocio() {
        var chamada = new ChamadaResiliente("teste", RAPIDA);
        AtomicInteger vezes = new AtomicInteger();

        var erro = assertThrows(StatusRuntimeException.class, () -> chamada.comRetentativas("op", () -> {
            vezes.incrementAndGet();
            throw Status.FAILED_PRECONDITION.withDescription("Categoria esgotada.").asRuntimeException();
        }));

        assertEquals(Status.Code.FAILED_PRECONDITION, erro.getStatus().getCode());
        assertEquals(1, vezes.get());
    }

    @Test
    void abreDisjuntorEFalhaSemChamarARede() {
        var chamada = new ChamadaResiliente("teste", RAPIDA);
        AtomicInteger vezes = new AtomicInteger();

        for (int i = 0; i < 2; i++) {
            assertThrows(StatusRuntimeException.class, () -> chamada.comRetentativas("op", () -> {
                vezes.incrementAndGet();
                throw Status.UNAVAILABLE.asRuntimeException();
            }));
        }
        assertEquals(6, vezes.get());
        assertEquals(Disjuntor.Estado.ABERTO, chamada.disjuntor().estado());

        var erro = assertThrows(StatusRuntimeException.class, () -> chamada.comRetentativas("op", () -> {
            vezes.incrementAndGet();
            return "não deveria chamar";
        }));
        assertEquals(Status.Code.UNAVAILABLE, erro.getStatus().getCode());
        assertEquals(6, vezes.get());
    }

    @Test
    void meioAbertoLiberaUmaChamadaEFechaComSucesso() {
        var relogio = new RelogioAjustavel();
        var disjuntor = new Disjuntor("teste", 1, Duration.ofSeconds(10), relogio);

        disjuntor.registrarFalha();
        assertFalse(disjuntor.permitir());

        relogio.avancar(Duration.ofSeconds(11));
        assertTrue(disjuntor.permitir());
        assertFalse(disjuntor.permitir(), "só uma chamada de teste por vez");

        disjuntor.registrarSucesso();
        assertEquals(Disjuntor.Estado.FECHADO, disjuntor.estado());
        assertTrue(disjuntor.permitir());
    }

    @Test
    void interpretaEnderecos() {
        assertEquals(new CanalGrpc.Alvo("ingressos-service:50051", false),
                     CanalGrpc.interpretar("ingressos-service:50051"));
        assertEquals(new CanalGrpc.Alvo("x.a.run.app:443", true),
                     CanalGrpc.interpretar("x.a.run.app:443"));
        assertEquals(new CanalGrpc.Alvo("x.a.run.app:443", true),
                     CanalGrpc.interpretar("https://x.a.run.app/"));
    }

    private static final class RelogioAjustavel extends Clock {
        private Instant agora = Instant.parse("2026-12-03T18:50:00Z");

        void avancar(Duration duracao) {
            agora = agora.plus(duracao);
        }

        @Override
        public Instant instant() {
            return agora;
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zona) {
            return this;
        }
    }
}
