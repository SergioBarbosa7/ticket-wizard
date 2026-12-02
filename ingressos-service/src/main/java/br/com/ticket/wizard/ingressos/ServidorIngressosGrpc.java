package br.com.ticket.wizard.ingressos;

import br.com.ticket.wizard.base.BancoDeDados;
import br.com.ticket.wizard.base.ServidorGrpc;

import javax.sql.DataSource;
import java.io.IOException;

public class ServidorIngressosGrpc {

    public static void main(String[] args) throws IOException, InterruptedException {
        DataSource dataSource = BancoDeDados.conectar("ingressos_db");
        var servico = new IngressoServiceImpl(dataSource, new CategoriaRepositorio(), new IngressoRepositorio(),
                                              new EmissaoRepositorio());

        ServidorGrpc.executar("ingressos-service", ServidorGrpc.porta(50051), servico);
    }
}
