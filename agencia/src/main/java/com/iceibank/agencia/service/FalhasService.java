package com.iceibank.agencia.service;

import com.iceibank.agencia.config.AgenciaProperties;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

/**
 * Injecao de falhas para os testes da Parte D (equivale ao falhas.js do roteiro):
 * derruba o processo em um ponto exato do protocolo, UMA unica vez. Um arquivo
 * marcador no volume impede que a agencia caia de novo toda vez que o Docker a
 * reiniciar (o que causaria um loop de quedas).
 *
 * Uso: define-se FALHA_2PC_<id> (ex.: $env:FALHA_2PC_0="participante-apos-votar")
 * e recria-se o container. Para repetir um cenario, apague o arquivo
 * /dados/falha-<id>-<ponto>.consumida.
 */
@Service
public class FalhasService {

    private final AgenciaProperties agenciaProperties;

    public FalhasService(AgenciaProperties agenciaProperties) {
        this.agenciaProperties = agenciaProperties;
    }

    public void falhar(String ponto) {
        String configurado = System.getenv("FALHA_2PC");
        if (configurado == null || !configurado.equals(ponto)) {
            return;
        }
        Path marcador = agenciaProperties.getDataDir()
                .resolve("falha-" + agenciaProperties.getIdAgencia() + "-" + ponto + ".consumida");
        if (Files.exists(marcador)) {
            return;
        }
        try {
            Files.writeString(marcador, Instant.now().toString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        System.err.println("[FALHA INJETADA] " + ponto + ": derrubando a agencia "
                + agenciaProperties.getIdAgencia() + " agora");
        System.err.flush();
        // halt (e nao exit): queda abrupta de verdade, sem rodar shutdown hooks nem
        // esperar requisicoes em andamento. Codigo != 0 faz o "restart: on-failure" reiniciar.
        Runtime.getRuntime().halt(1);
    }
}
