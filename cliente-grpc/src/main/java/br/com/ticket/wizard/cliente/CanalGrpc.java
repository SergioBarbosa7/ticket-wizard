package br.com.ticket.wizard.cliente;

import io.grpc.ClientInterceptor;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;

import java.util.Locale;

// Cria o canal gRPC a partir do endereço vindo de variável de ambiente. Aceita:
//   ingressos-service:50051                      -> texto puro (docker compose, rede local)
//   ingressos-service-xyz.a.run.app:443          -> TLS (Cloud Run)
//   https://ingressos-service-xyz.a.run.app      -> TLS na porta 443 (URL copiada do console)
// No Cloud Run o tráfego externo só entra por HTTPS na 443; o serviço recebe HTTP/2
// sem TLS (h2c) na porta $PORT, porque o próprio Google termina o TLS.
// Todo canal com TLS leva o token de identidade do Google: os serviços do Cloud Run são privados.
public final class CanalGrpc {

    private CanalGrpc() {
    }

    public static ManagedChannel criar(String endereco, ClientInterceptor... interceptadores) {
        Alvo alvo = interpretar(endereco);
        ManagedChannelBuilder<?> builder = ManagedChannelBuilder.forTarget(alvo.hostEPorta());
        if (alvo.tls()) {
            builder.useTransportSecurity()
                   .intercept(new TokenDeIdentidade(alvo.audiencia()));
        } else {
            builder.usePlaintext();
        }
        return builder.intercept(interceptadores).build();
    }

    static Alvo interpretar(String endereco) {
        if (endereco == null || endereco.isBlank()) {
            throw new IllegalArgumentException("Endereço gRPC vazio.");
        }
        String texto = endereco.trim();
        String minusculo = texto.toLowerCase(Locale.ROOT);
        boolean https = minusculo.startsWith("https://");
        if (https || minusculo.startsWith("http://")) {
            texto = texto.substring(texto.indexOf("://") + 3);
        }
        int barra = texto.indexOf('/');
        if (barra >= 0) {
            texto = texto.substring(0, barra);
        }
        boolean temPorta = texto.lastIndexOf(':') > 0;
        if (!temPorta) {
            texto = texto + (https ? ":443" : ":80");
        }
        boolean tls = https || texto.endsWith(":443");
        return new Alvo(texto, tls);
    }

    record Alvo(String hostEPorta, boolean tls) {
        String audiencia() {
            return "https://" + hostEPorta.substring(0, hostEPorta.lastIndexOf(':'));
        }
    }
}
