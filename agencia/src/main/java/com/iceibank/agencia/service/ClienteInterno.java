package com.iceibank.agencia.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iceibank.agencia.config.AgenciaProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Cliente HTTP para falar com as OUTRAS agencias nas rotas internas (equivale ao
 * clienteInterno.js do roteiro): ja anexa o token compartilhado (x-token-interno)
 * em todas as requisicoes e devolve status + corpo JSON, sem lancar excecao para
 * respostas 4xx/5xx (so para falha de rede/timeout).
 */
@Component
public class ClienteInterno {

    public record Resposta(int status, Map<String, Object> corpo) {
        public boolean sucesso() {
            return status >= 200 && status < 300;
        }
    }

    private final AgenciaProperties agenciaProperties;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    public ClienteInterno(AgenciaProperties agenciaProperties) {
        this.agenciaProperties = agenciaProperties;
    }

    public Resposta post(String url, Object corpo, long timeoutMs) throws IOException, InterruptedException {
        HttpRequest requisicao = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(timeoutMs))
                .header("Content-Type", "application/json")
                .header("x-token-interno", agenciaProperties.getTokenInterno())
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(corpo)))
                .build();
        return enviar(requisicao);
    }

    public Resposta get(String url, long timeoutMs) throws IOException, InterruptedException {
        HttpRequest requisicao = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(timeoutMs))
                .header("x-token-interno", agenciaProperties.getTokenInterno())
                .GET()
                .build();
        return enviar(requisicao);
    }

    private Resposta enviar(HttpRequest requisicao) throws IOException, InterruptedException {
        HttpResponse<String> resposta = http.send(requisicao, HttpResponse.BodyHandlers.ofString());
        Map<String, Object> corpo = new LinkedHashMap<>();
        String texto = resposta.body();
        if (texto != null && !texto.isBlank()) {
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> lido = objectMapper.readValue(texto, Map.class);
                corpo = lido;
            } catch (IOException e) {
                corpo.put("erro", texto);
            }
        }
        return new Resposta(resposta.statusCode(), corpo);
    }
}
