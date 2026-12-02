package br.com.ticket.wizard.gateway.config;

import br.com.ticket.wizard.cliente.CanalGrpc;
import br.com.ticket.wizard.cliente.ChamadaResiliente;
import br.com.ticket.wizard.grpc.ingressos.IngressoServiceGrpc;
import br.com.ticket.wizard.grpc.pedidos.PedidoServiceGrpc;
import br.com.ticket.wizard.grpc.usuarios.UsuarioServiceGrpc;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.ManagedChannel;
import io.grpc.MethodDescriptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

// Um canal gRPC por microsserviço. O endereço vem de variável de ambiente: host:porta na
// rede local (texto puro) ou a URL https://...run.app do serviço no Cloud Run (TLS).
@Configuration
public class GrpcConfig {

    private static final Logger LOG = LoggerFactory.getLogger(GrpcConfig.class);

    private static ManagedChannel canal(String nome, String alvo, Duration prazo) {
        LOG.info("Canal gRPC para {}: {}", nome, alvo);
        return CanalGrpc.criar(alvo, new PrazoPorChamada(prazo));
    }

    private static ChamadaResiliente resiliencia(String nome, GatewayProperties.Resiliencia config) {
        return new ChamadaResiliente(nome, new ChamadaResiliente.Politica(
                config.tentativas(),
                Duration.ofMillis(config.esperaInicialMs()),
                Duration.ofSeconds(2),
                config.falhasParaAbrir(),
                Duration.ofSeconds(config.segundosAberto())));
    }

    @Bean(destroyMethod = "shutdown")
    ManagedChannel canalUsuarios(GatewayProperties propriedades) {
        return canal("usuarios-service", propriedades.servicos().usuarios(),
                     Duration.ofSeconds(propriedades.resiliencia().prazoSegundos()));
    }

    @Bean(destroyMethod = "shutdown")
    ManagedChannel canalIngressos(GatewayProperties propriedades) {
        return canal("ingressos-service", propriedades.servicos().ingressos(),
                     Duration.ofSeconds(propriedades.resiliencia().prazoSegundos()));
    }

    // O RealizarPedido pode esperar as retentativas do pedidos-service ao ingressos-service:
    // o prazo precisa ser maior que o pior caso delas (3 x 5s + esperas).
    @Bean(destroyMethod = "shutdown")
    ManagedChannel canalPedidos(GatewayProperties propriedades) {
        return canal("pedidos-service", propriedades.servicos().pedidos(),
                     Duration.ofSeconds(propriedades.resiliencia().prazoPedidosSegundos()));
    }

    @Bean
    UsuarioServiceGrpc.UsuarioServiceBlockingStub usuarioStub(@Qualifier("canalUsuarios") ManagedChannel canal) {
        return UsuarioServiceGrpc.newBlockingStub(canal);
    }

    @Bean
    IngressoServiceGrpc.IngressoServiceBlockingStub ingressoStub(@Qualifier("canalIngressos") ManagedChannel canal) {
        return IngressoServiceGrpc.newBlockingStub(canal);
    }

    @Bean
    PedidoServiceGrpc.PedidoServiceBlockingStub pedidoStub(@Qualifier("canalPedidos") ManagedChannel canal) {
        return PedidoServiceGrpc.newBlockingStub(canal);
    }

    @Bean
    ChamadaResiliente resilienciaUsuarios(GatewayProperties propriedades) {
        return resiliencia("usuarios-service", propriedades.resiliencia());
    }

    @Bean
    ChamadaResiliente resilienciaIngressos(GatewayProperties propriedades) {
        return resiliencia("ingressos-service", propriedades.resiliencia());
    }

    @Bean
    ChamadaResiliente resilienciaPedidos(GatewayProperties propriedades) {
        return resiliencia("pedidos-service", propriedades.resiliencia());
    }

    // O prazo precisa ser calculado a cada chamada: um deadline fixado no stub contaria a
    // partir da criação do bean e expiraria depois de alguns segundos.
    private record PrazoPorChamada(Duration prazo) implements ClientInterceptor {
        @Override
        public <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(MethodDescriptor<ReqT, RespT> metodo,
                                                                   CallOptions opcoes,
                                                                   Channel proximo) {
            return proximo.newCall(metodo, opcoes.getDeadline() == null
                                           ? opcoes.withDeadlineAfter(prazo.toMillis(), TimeUnit.MILLISECONDS)
                                           : opcoes);
        }
    }
}
