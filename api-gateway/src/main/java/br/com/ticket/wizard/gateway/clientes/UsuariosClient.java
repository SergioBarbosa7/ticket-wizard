package br.com.ticket.wizard.gateway.clientes;

import br.com.ticket.wizard.gateway.web.dto.LoginRequest;
import br.com.ticket.wizard.gateway.web.dto.RegistroRequest;
import br.com.ticket.wizard.gateway.web.dto.UsuarioDto;
import br.com.ticket.wizard.grpc.usuarios.AutenticarRequest;
import br.com.ticket.wizard.grpc.usuarios.CadastrarUsuarioRequest;
import br.com.ticket.wizard.grpc.usuarios.Papel;
import br.com.ticket.wizard.grpc.usuarios.UsuarioServiceGrpc;
import br.com.ticket.wizard.cliente.ChamadaResiliente;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

@Component
public class UsuariosClient {

    private static final Logger LOG = LoggerFactory.getLogger(UsuariosClient.class);

    private final UsuarioServiceGrpc.UsuarioServiceBlockingStub stub;
    private final ChamadaResiliente resiliencia;

    public UsuariosClient(UsuarioServiceGrpc.UsuarioServiceBlockingStub stub,
                          @Qualifier("resilienciaUsuarios") ChamadaResiliente resiliencia) {
        this.stub = stub;
        this.resiliencia = resiliencia;
    }

    public UsuarioDto cadastrar(RegistroRequest dados) {
        LOG.info("gRPC -> usuarios-service.Cadastrar");
        var requisicao = CadastrarUsuarioRequest.newBuilder()
                                                .setNome(dados.nome())
                                                .setEmail(dados.email())
                                                .setSenha(dados.senha())
                                                .setPapel(Papel.valueOf(dados.papel().name()))
                                                .build();
        // Escrita: sem retentativa automática.
        return UsuarioDto.de(resiliencia.semRetentativas("Cadastrar", () -> stub.cadastrar(requisicao)));
    }

    public UsuarioDto autenticar(LoginRequest dados) {
        LOG.info("gRPC -> usuarios-service.Autenticar");
        var requisicao = AutenticarRequest.newBuilder()
                                          .setEmail(dados.email())
                                          .setSenha(dados.senha())
                                          .build();
        // Só leitura: pode repetir com segurança.
        return UsuarioDto.de(resiliencia.comRetentativas("Autenticar", () -> stub.autenticar(requisicao)));
    }
}
