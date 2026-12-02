package br.com.ticket.wizard.gateway.web;

import br.com.ticket.wizard.gateway.clientes.PedidosClient;
import br.com.ticket.wizard.gateway.seguranca.FiltroJwt;
import br.com.ticket.wizard.gateway.seguranca.UsuarioAutenticado;
import br.com.ticket.wizard.gateway.web.dto.PedidoDto;
import br.com.ticket.wizard.gateway.web.dto.PedidoRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/pedidos")
public class PedidoController {

    private final PedidosClient pedidos;

    public PedidoController(PedidosClient pedidos) {
        this.pedidos = pedidos;
    }

    // 201: pedido CONFIRMADO. 202: pedido aceito, mas PENDENTE porque o ingressos-service
    // está fora do ar; o pedidos-service conclui sozinho quando ele voltar.
    @PostMapping
    public ResponseEntity<PedidoDto> realizar(@Valid @RequestBody PedidoRequest dados,
                                              @RequestAttribute(FiltroJwt.ATRIBUTO_USUARIO) UsuarioAutenticado usuario) {
        PedidoDto pedido = pedidos.realizar(dados, usuario.id());
        HttpStatus status = "PENDENTE".equals(pedido.status()) ? HttpStatus.ACCEPTED : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(pedido);
    }

    @GetMapping
    public List<PedidoDto> listar(@RequestAttribute(FiltroJwt.ATRIBUTO_USUARIO) UsuarioAutenticado usuario) {
        return pedidos.listar(usuario.id());
    }
}
