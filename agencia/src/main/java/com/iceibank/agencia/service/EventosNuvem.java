package com.iceibank.agencia.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.iceibank.agencia.config.AgenciaProperties;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Publica, em um topico SNS (na nuvem local, o LocalStack), o resultado de cada
 * transferencia decidida. E uma notificacao "melhor esforco": acontece FORA do
 * caminho critico do 2PC. Se a nuvem estiver fora do ar, a transferencia nao e
 * afetada (so o comprovante deixa de ser gerado).
 *
 * So fica ativo se SNS_TOPIC_ARN estiver definido; o endpoint vem de
 * AWS_ENDPOINT_URL (ex.: http://localstack:4566).
 *
 * Observacao: para nao acrescentar dependencias ao projeto, a chamada usa a API
 * "query" do SNS por HTTP (Action=Publish). O LocalStack aceita a requisicao sem
 * assinatura valida; na AWS real seria necessario o SDK (que assina com SigV4).
 */
@Service
public class EventosNuvem {

    private static final Duration TIMEOUT = Duration.ofSeconds(2);

    private final AgenciaProperties agenciaProperties;
    private final RelogioVetorial relogio;
    private final RegistroEventos registro;
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

    private final String topico = ambiente("SNS_TOPIC_ARN");
    private final String endpoint = ambiente("AWS_ENDPOINT_URL");
    private final String regiao = ambiente("AWS_REGION").isEmpty() ? "us-east-1" : ambiente("AWS_REGION");

    public EventosNuvem(AgenciaProperties agenciaProperties, RelogioVetorial relogio, RegistroEventos registro) {
        this.agenciaProperties = agenciaProperties;
        this.relogio = relogio;
        this.registro = registro;
    }

    private static String ambiente(String nome) {
        String valor = System.getenv(nome);
        return valor == null ? "" : valor.trim();
    }

    public boolean ativo() {
        return !topico.isEmpty() && !endpoint.isEmpty();
    }

    /** Publicacao simples (sem registrar origem): ver {@link #publicarDecisao(Map, boolean, String)}. */
    public CompletableFuture<Boolean> publicarDecisao(Map<String, Object> coord) {
        return publicarDecisao(coord, true, "decisao");
    }

    /**
     * Publica a decisao no SNS. Nunca lanca excecao e nunca bloqueia: o resultado (true = o SNS
     * confirmou com HTTP 200) vem no CompletableFuture, que nunca termina com erro. A coordenadora
     * usa esse resultado para marcar o evento como publicado (padrao outbox).
     *
     * @param registrarFalha se false, a falha nao gera evento no log (evita ruido nas tentativas
     *                       repetidas do outbox enquanto a nuvem estiver fora do ar)
     * @param origem         "decisao" (tentativa imediata) ou "outbox" (nova tentativa), so para o log
     */
    @SuppressWarnings("unchecked")
    public CompletableFuture<Boolean> publicarDecisao(Map<String, Object> coord, boolean registrarFalha,
                                                      String origem) {
        if (!ativo()) {
            return CompletableFuture.completedFuture(false);
        }
        String txId = String.valueOf(coord.get("txId"));
        try {
            List<Map<String, Object>> participantes = (List<Map<String, Object>>) coord.get("participantes");
            Map<String, Object> debito = operacao(participantes, "DEBITO");
            Map<String, Object> credito = operacao(participantes, "CREDITO");

            // decididaEm vem da propria decisao (gravada em disco): reenvios levam o MESMO evento.
            Object decididaEm = coord.get("decididaEm");

            Map<String, Object> evento = new LinkedHashMap<>();
            evento.put("txId", txId);
            evento.put("resultado", coord.get("decisao")); // COMMIT ou ABORT
            evento.put("idOrigem", debito.get("idConta"));
            evento.put("idDestino", credito.get("idConta"));
            evento.put("valor", debito.get("valor"));
            evento.put("coordenador", agenciaProperties.getIdAgencia());
            evento.put("decididaEm", decididaEm != null ? decididaEm : Instant.now().toString());

            String corpo = "Action=Publish&Version=2010-03-31"
                    + "&TopicArn=" + codificar(topico)
                    + "&Message=" + codificar(json.writeValueAsString(evento));

            String data = LocalDate.now(ZoneOffset.UTC).format(DateTimeFormatter.BASIC_ISO_DATE);
            HttpRequest requisicao = HttpRequest.newBuilder(URI.create(endpoint.replaceAll("/+$", "") + "/"))
                    .timeout(TIMEOUT)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    // credenciais ficticias: o LocalStack so usa a regiao deste cabecalho
                    .header("Authorization", "AWS4-HMAC-SHA256 Credential=test/" + data + "/" + regiao
                            + "/sns/aws4_request, SignedHeaders=host, Signature=local")
                    .POST(HttpRequest.BodyPublishers.ofString(corpo))
                    .build();

            return http.sendAsync(requisicao, HttpResponse.BodyHandlers.ofString())
                    .handle((resposta, erro) -> {
                        try {
                            if (erro == null && resposta.statusCode() == 200) {
                                registro.registrar("NUVEM_EVENTO_PUBLICADO", relogio.eventoLocal(),
                                        Map.of("txId", txId, "origem", origem));
                                return true;
                            }
                            if (registrarFalha) {
                                String motivo = erro != null
                                        ? (erro.getCause() != null ? erro.getCause() : erro).getClass().getSimpleName()
                                        : "HTTP " + resposta.statusCode();
                                registro.registrar("NUVEM_PUBLICACAO_FALHOU", relogio.eventoLocal(),
                                        Map.of("txId", txId, "erro", motivo));
                            }
                        } catch (RuntimeException ignorada) {
                            // registrar o log nunca pode afetar a coordenacao
                        }
                        return false;
                    });
        } catch (Exception erro) {
            if (registrarFalha) {
                registro.registrar("NUVEM_PUBLICACAO_FALHOU", relogio.eventoLocal(),
                        Map.of("txId", txId, "erro", erro.getClass().getSimpleName()));
            }
            return CompletableFuture.completedFuture(false);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> operacao(List<Map<String, Object>> participantes, String tipo) {
        for (Map<String, Object> p : participantes) {
            Map<String, Object> op = (Map<String, Object>) p.get("operacao");
            if (tipo.equals(op.get("tipo"))) {
                return op;
            }
        }
        throw new IllegalStateException("operacao " + tipo + " ausente");
    }

    private static String codificar(String texto) {
        return URLEncoder.encode(texto, StandardCharsets.UTF_8);
    }
}
