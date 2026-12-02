package br.com.ticket.wizard.pedidos;

import br.com.ticket.wizard.base.Ambiente;
import br.com.ticket.wizard.base.BancoDeDados;
import br.com.ticket.wizard.base.ServidorGrpc;
import br.com.ticket.wizard.cliente.CanalGrpc;
import br.com.ticket.wizard.cliente.ChamadaResiliente;
import br.com.ticket.wizard.grpc.ingressos.IngressoServiceGrpc;
import io.grpc.ManagedChannel;

import javax.sql.DataSource;
import java.io.IOException;
import java.time.Duration;

public class ServidorPedidosGrpc {

    public static void main(String[] args) throws IOException, InterruptedException {
        DataSource dataSource = BancoDeDados.conectar("pedidos_db");

        // Local: ingressos-service:50051 (texto puro). Cloud Run: URL https://... (TLS na 443).
        // O canal conecta sob demanda e reconecta sozinho: o pedidos-service pode subir antes do ingressos.
        ManagedChannel canalIngressos = CanalGrpc.criar(Ambiente.ou("INGRESSOS_SERVICE_HOST", "localhost:50051"));
        var politica = new ChamadaResiliente.Politica(
                Ambiente.inteiro("RETENTATIVAS_MAX", 3),
                Duration.ofMillis(Ambiente.inteiro("RETENTATIVA_ESPERA_INICIAL_MS", 300)),
                Duration.ofSeconds(2),
                Ambiente.inteiro("DISJUNTOR_FALHAS_PARA_ABRIR", 3),
                Duration.ofSeconds(Ambiente.inteiro("DISJUNTOR_SEGUNDOS_ABERTO", 20)));

        var pedidos = new PedidoRepositorio();
        var processador = new ProcessadorDePedidos(dataSource, pedidos, IngressoServiceGrpc.newBlockingStub(canalIngressos),
                                                   new ChamadaResiliente("ingressos-service", politica));
        var reprocessador = new ReprocessadorDePedidos(dataSource, pedidos, processador,
                                                       Ambiente.inteiro("REPROCESSAR_PEDIDOS_COM_SEGUNDOS", 30));
        reprocessador.iniciar(Ambiente.inteiro("REPROCESSAR_A_CADA_SEGUNDOS", 15));

        ServidorGrpc.executar("pedidos-service", ServidorGrpc.porta(50052), () -> {
            reprocessador.parar();
            canalIngressos.shutdown();
        }, new PedidoServiceImpl(dataSource, pedidos, processador));
    }
}
