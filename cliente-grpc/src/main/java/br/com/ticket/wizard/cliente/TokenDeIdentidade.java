package br.com.ticket.wizard.cliente;

import io.grpc.CallCredentials;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Status;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executor;

// Os serviços gRPC no Cloud Run são privados: o Google só entrega a chamada se ela trouxer um
// token de identidade (JWT) emitido para a URL do serviço de destino (a "audiência"). O token
// vem do servidor de metadados da própria instância, assinado para a conta de serviço do
// contêiner, e vale 1 hora. Só é usado em canais com TLS; no compose (texto puro) não existe.
final class TokenDeIdentidade implements ClientInterceptor {

    interface Emissor {
        String emitir(String audiencia) throws IOException;
    }

    private static final Metadata.Key<String> AUTORIZACAO =
            Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);

    private static final String SERVIDOR_DE_METADADOS =
            "http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/identity";

    private static final Duration VALIDADE_NO_CACHE = Duration.ofMinutes(50);

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    private final String audiencia;
    private final Emissor emissor;
    private final Clock relogio;
    private String token;
    private Instant renovarEm = Instant.MIN;

    private final CallCredentials credenciais = new CallCredentials() {
        @Override
        public void applyRequestMetadata(RequestInfo informacoes, Executor executor, MetadataApplier aplicador) {
            executor.execute(() -> {
                try {
                    Metadata cabecalhos = new Metadata();
                    cabecalhos.put(AUTORIZACAO, "Bearer " + token());
                    aplicador.apply(cabecalhos);
                } catch (IOException erro) {
                    // UNAVAILABLE (e não UNAUTHENTICATED) para a retentativa tratar como falha de infraestrutura.
                    aplicador.fail(Status.UNAVAILABLE.withDescription("Sem token de identidade do Google.")
                                         .withCause(erro));
                }
            });
        }
    };

    TokenDeIdentidade(String audiencia) {
        this(audiencia, TokenDeIdentidade::pedirAoServidorDeMetadados, Clock.systemUTC());
    }

    TokenDeIdentidade(String audiencia, Emissor emissor, Clock relogio) {
        this.audiencia = audiencia;
        this.emissor = emissor;
        this.relogio = relogio;
    }

    synchronized String token() throws IOException {
        Instant agora = relogio.instant();
        if (token == null || !agora.isBefore(renovarEm)) {
            token = emissor.emitir(audiencia);
            renovarEm = agora.plus(VALIDADE_NO_CACHE);
        }
        return token;
    }

    @Override
    public <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(MethodDescriptor<ReqT, RespT> metodo,
                                                               CallOptions opcoes,
                                                               Channel proximo) {
        return proximo.newCall(metodo, opcoes.withCallCredentials(credenciais));
    }

    private static String pedirAoServidorDeMetadados(String audiencia) throws IOException {
        URI endereco = URI.create(SERVIDOR_DE_METADADOS + "?audience="
                                  + URLEncoder.encode(audiencia, StandardCharsets.UTF_8));
        HttpRequest requisicao = HttpRequest.newBuilder(endereco)
                                            .header("Metadata-Flavor", "Google")
                                            .timeout(Duration.ofSeconds(3))
                                            .build();
        try {
            HttpResponse<String> resposta = HTTP.send(requisicao, HttpResponse.BodyHandlers.ofString());
            if (resposta.statusCode() != 200) {
                throw new IOException("Servidor de metadados respondeu " + resposta.statusCode());
            }
            return resposta.body().trim();
        } catch (InterruptedException interrupcao) {
            Thread.currentThread().interrupt();
            throw new IOException("Pedido de token interrompido", interrupcao);
        }
    }
}
