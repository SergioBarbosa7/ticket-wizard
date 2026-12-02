package br.com.ticket.wizard.cliente;

import io.grpc.CallOptions;
import io.grpc.Metadata;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.MethodDescriptor;
import io.grpc.Server;
import io.grpc.ServerBuilder;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.ServerServiceDefinition;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.ServerCalls;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TokenDeIdentidadeTest {

    private static final String AUDIENCIA = "https://ingressos-service-1.southamerica-east1.run.app";

    private static class RelogioManual extends Clock {
        private Instant agora = Instant.parse("2026-12-03T21:00:00Z");

        void avancar(Duration tempo) {
            agora = agora.plus(tempo);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zona) {
            return this;
        }

        @Override
        public Instant instant() {
            return agora;
        }
    }

    @Test
    void pedeOTokenParaAAudienciaDoDestino() throws IOException {
        List<String> audiencias = new ArrayList<>();
        var token = new TokenDeIdentidade(AUDIENCIA, audiencia -> {
            audiencias.add(audiencia);
            return "jwt-1";
        }, new RelogioManual());

        assertEquals("jwt-1", token.token());
        assertEquals(List.of(AUDIENCIA), audiencias);
    }

    @Test
    void reaproveitaOTokenDentroDaValidade() throws IOException {
        var relogio = new RelogioManual();
        List<String> emitidos = new ArrayList<>();
        var token = new TokenDeIdentidade(AUDIENCIA, audiencia -> {
            emitidos.add(audiencia);
            return "jwt-" + emitidos.size();
        }, relogio);

        token.token();
        relogio.avancar(Duration.ofMinutes(49));

        assertEquals("jwt-1", token.token());
        assertEquals(1, emitidos.size());
    }

    @Test
    void renovaOTokenAntesDeExpirar() throws IOException {
        var relogio = new RelogioManual();
        List<String> emitidos = new ArrayList<>();
        var token = new TokenDeIdentidade(AUDIENCIA, audiencia -> {
            emitidos.add(audiencia);
            return "jwt-" + emitidos.size();
        }, relogio);

        token.token();
        relogio.avancar(Duration.ofMinutes(51));

        assertEquals("jwt-2", token.token());
    }

    @Test
    void repassaAFalhaDoServidorDeMetadados() {
        var token = new TokenDeIdentidade(AUDIENCIA, audiencia -> {
            throw new IOException("sem rede");
        }, new RelogioManual());

        assertThrows(IOException.class, token::token);
    }

    @Test
    void canalComTlsUsaAUrlDoServicoComoAudiencia() {
        assertEquals(AUDIENCIA, CanalGrpc.interpretar(AUDIENCIA).audiencia());
        assertEquals(AUDIENCIA, CanalGrpc.interpretar("ingressos-service-1.southamerica-east1.run.app:443").audiencia());
        assertEquals(AUDIENCIA, CanalGrpc.interpretar(AUDIENCIA + "/").audiencia());
    }

    @Test
    void canalEmTextoPuroNaoUsaTls() {
        assertFalse(CanalGrpc.interpretar("ingressos-service:50051").tls());
        assertTrue(CanalGrpc.interpretar(AUDIENCIA).tls());
    }

    private static final MethodDescriptor.Marshaller<String> TEXTO = new MethodDescriptor.Marshaller<>() {
        @Override
        public InputStream stream(String valor) {
            return new ByteArrayInputStream(valor.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public String parse(InputStream fluxo) {
            try {
                return new String(fluxo.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException erro) {
                throw new UncheckedIOException(erro);
            }
        }
    };

    private static final MethodDescriptor<String, String> ECO = MethodDescriptor.<String, String>newBuilder()
            .setType(MethodDescriptor.MethodType.UNARY)
            .setFullMethodName("teste.Eco/Dizer")
            .setRequestMarshaller(TEXTO)
            .setResponseMarshaller(TEXTO)
            .build();

    private static Server servidorQueGuardaAutorizacao(AtomicReference<String> recebida) throws IOException {
        ServerInterceptor captura = new ServerInterceptor() {
            @Override
            public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> chamada,
                                                                         Metadata cabecalhos,
                                                                         ServerCallHandler<ReqT, RespT> proximo) {
                recebida.set(cabecalhos.get(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER)));
                return proximo.startCall(chamada, cabecalhos);
            }
        };
        ServerServiceDefinition servico = ServerServiceDefinition.builder("teste.Eco")
                .addMethod(ECO, ServerCalls.asyncUnaryCall((pedido, resposta) -> {
                    resposta.onNext(pedido);
                    resposta.onCompleted();
                }))
                .build();
        return ServerBuilder.forPort(0).addService(ServerInterceptors.intercept(servico, captura)).build().start();
    }

    @Test
    void chamadaGrpcLevaOTokenNoCabecalhoAuthorization() throws Exception {
        AtomicReference<String> recebida = new AtomicReference<>();
        Server servidor = servidorQueGuardaAutorizacao(recebida);
        ManagedChannel canal = ManagedChannelBuilder.forAddress("localhost", servidor.getPort())
                .usePlaintext()
                .intercept(new TokenDeIdentidade(AUDIENCIA, audiencia -> "jwt-de-teste", new RelogioManual()))
                .build();
        try {
            assertEquals("oi", ClientCalls.blockingUnaryCall(canal, ECO, CallOptions.DEFAULT, "oi"));
            assertEquals("Bearer jwt-de-teste", recebida.get());
        } finally {
            canal.shutdownNow();
            servidor.shutdownNow();
        }
    }

    @Test
    void semTokenAChamadaFalhaComoUnavailableParaSerRepetida() throws Exception {
        Server servidor = servidorQueGuardaAutorizacao(new AtomicReference<>());
        ManagedChannel canal = ManagedChannelBuilder.forAddress("localhost", servidor.getPort())
                .usePlaintext()
                .intercept(new TokenDeIdentidade(AUDIENCIA, audiencia -> {
                    throw new IOException("sem rede");
                }, new RelogioManual()))
                .build();
        try {
            var erro = assertThrows(StatusRuntimeException.class,
                                    () -> ClientCalls.blockingUnaryCall(canal, ECO, CallOptions.DEFAULT, "oi"));
            assertEquals(Status.Code.UNAVAILABLE, erro.getStatus().getCode());
            assertTrue(ChamadaResiliente.falhaDeInfraestrutura(erro));
        } finally {
            canal.shutdownNow();
            servidor.shutdownNow();
        }
    }
}
