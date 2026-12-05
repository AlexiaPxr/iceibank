package com.iceibank.agencia.config;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Equivalente ao agencia/src/config.js do roteiro: particionamento das contas
 * entre as 3 agencias, identidade desta instancia e configuracao por variaveis
 * de ambiente (necessaria para rodar em containers).
 *
 *  - AGENCIA_ID        0, 1 ou 2
 *  - PORTA_BASE        porta da agencia 0 (as outras somam o id); padrao 4000 + OFFSET
 *  - AGENCIAS_HOSTS    hosts das 3 agencias (em containers: agencia-0,agencia-1,agencia-2)
 *  - AGENCIA_URL_<id>  sobrescreve a URL completa de uma agencia
 *  - DATA_DIR          onde ficam estado e logs (em containers: um volume, /dados)
 *  - TOKEN_INTERNO     segredo compartilhado das rotas internas (Bully e 2PC)
 */
@Component
public class AgenciaProperties {

    public static final int NUMERO_AGENCIAS = 3;

    @Value("${AGENCIA_ID:0}")
    private int idAgencia;

    @Value("${OFFSET:0}")
    private int offset;

    @Value("${AGENCIAS_HOSTS:localhost,localhost,localhost}")
    private String hostsConfigurados;

    @Value("${DATA_DIR:data}")
    private String dataDir;

    @Value("${TOKEN_INTERNO:}")
    private String tokenInterno;

    private List<AgenciaInfo> agencias;

    /** Porta da agencia 0: PORTA_BASE, ou 4000 + OFFSET quando nao informada. */
    public static int portaBase() {
        String env = System.getenv("PORTA_BASE");
        if (env != null && !env.isBlank()) {
            return Integer.parseInt(env.trim());
        }
        return 4000 + Integer.parseInt(System.getenv().getOrDefault("OFFSET", "0"));
    }

    @PostConstruct
    public void inicializar() {
        if (tokenInterno == null || tokenInterno.isBlank()) {
            throw new IllegalStateException(
                    "Defina TOKEN_INTERNO (segredo compartilhado entre as agencias).");
        }
        String[] hosts = hostsConfigurados.split(",");
        if (hosts.length != NUMERO_AGENCIAS) {
            throw new IllegalStateException(
                    "AGENCIAS_HOSTS deve ter " + NUMERO_AGENCIAS + " hosts separados por virgula.");
        }

        int portaBase = portaBase();
        List<AgenciaInfo> lista = new ArrayList<>();
        for (int id = 0; id < NUMERO_AGENCIAS; id++) {
            String sobrescrita = System.getenv("AGENCIA_URL_" + id);
            String url = (sobrescrita != null && !sobrescrita.isBlank())
                    ? sobrescrita.trim()
                    : "http://" + hosts[id].trim() + ":" + (portaBase + id);
            lista.add(new AgenciaInfo(id, url));
        }
        agencias = List.copyOf(lista);
    }

    public int getIdAgencia() {
        return idAgencia;
    }

    public int getOffset() {
        return offset;
    }

    public Path getDataDir() {
        return Path.of(dataDir);
    }

    public String getTokenInterno() {
        return tokenInterno;
    }

    public List<AgenciaInfo> getAgencias() {
        return agencias;
    }

    /** Regra de particionamento: id_conta % numero_de_agencias. */
    public int agenciaResponsavel(int idConta) {
        return Math.floorMod(idConta, NUMERO_AGENCIAS);
    }

    public String urlDaAgencia(int idAgenciaAlvo) {
        return agencias.stream()
                .filter(a -> a.id() == idAgenciaAlvo)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Agência não configurada: " + idAgenciaAlvo))
                .url();
    }

    public record AgenciaInfo(int id, String url) {
    }
}
