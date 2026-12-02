package br.com.ticket.wizard.base;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;

public final class BancoDeDados {

    private static final Logger LOG = LoggerFactory.getLogger(BancoDeDados.class);

    private BancoDeDados() {
    }

    // Dois modos, escolhidos pelas variáveis de ambiente:
    //
    //   CLOUD_SQL_INSTANCE=projeto:regiao:instancia  -> Cloud SQL (produção no GCP). A conexão
    //       passa pelo conector oficial do Cloud SQL, que autentica com a conta de serviço do
    //       Cloud Run (IAM) e criptografa o tráfego. O banco não precisa de IP liberado.
    //   DB_URL=jdbc:postgresql://host:5432/banco     -> PostgreSQL comum (docker compose).
    //
    // A senha não tem padrão: segredo não fica no código.
    public static DataSource conectar(String nomeDoBanco) {
        String banco = Ambiente.ou("DB_NAME", nomeDoBanco);
        String instancia = Ambiente.ou("CLOUD_SQL_INSTANCE", "");

        HikariConfig config = new HikariConfig();
        if (instancia.isBlank()) {
            config.setJdbcUrl(Ambiente.ou("DB_URL", "jdbc:postgresql://localhost:5432/" + banco));
        } else {
            config.setJdbcUrl("jdbc:postgresql:///" + banco);
            config.addDataSourceProperty("socketFactory", "com.google.cloud.sql.postgres.SocketFactory");
            config.addDataSourceProperty("cloudSqlInstance", instancia);
        }
        config.setUsername(Ambiente.ou("DB_USER", "ticket"));
        config.setPassword(Ambiente.obrigatoria("DB_PASSWORD"));
        // O Cloud SQL menor aceita poucas conexões e cada instância do Cloud Run abre o seu pool.
        config.setMaximumPoolSize(Ambiente.inteiro("DB_POOL_SIZE", 5));
        config.setMinimumIdle(1);
        // O banco pode demorar a subir junto com o compose: espera antes de desistir.
        config.setInitializationFailTimeout(60_000);

        HikariDataSource dataSource = new HikariDataSource(config);
        LOG.info("Conectado ao banco {}{}", banco, instancia.isBlank() ? " em " + config.getJdbcUrl()
                                                                       : " no Cloud SQL " + instancia);

        var resultado = Flyway.configure()
                              .dataSource(dataSource)
                              .locations("classpath:db/migration")
                              .load()
                              .migrate();
        LOG.info("Migrações aplicadas: {} (versão atual: {})", resultado.migrationsExecuted, resultado.targetSchemaVersion);
        return dataSource;
    }
}
