package br.com.ticket.wizard.gateway.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.util.List;

@Validated
@ConfigurationProperties("gateway")
public record GatewayProperties(@Valid @NotNull Jwt jwt,
                                @Valid @NotNull Servicos servicos,
                                @NotNull Cors cors,
                                @Valid @NotNull Resiliencia resiliencia) {

    public record Jwt(@NotBlank String secret, @Positive long expiracaoSegundos) {
    }

    public record Servicos(@NotBlank String usuarios, @NotBlank String ingressos, @NotBlank String pedidos) {
    }

    public record Cors(List<String> origens) {
    }

    public record Resiliencia(@Min(1) int tentativas,
                              @Positive long esperaInicialMs,
                              @Min(1) int falhasParaAbrir,
                              @Positive long segundosAberto,
                              @Positive long prazoSegundos,
                              @Positive long prazoPedidosSegundos) {
    }
}
