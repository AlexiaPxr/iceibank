package com.iceibank.agencia.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iceibank.agencia.config.AgenciaProperties;
import com.iceibank.agencia.model.Conta;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Estado duravel da agencia (equivale ao armazenamento.js do roteiro).
 *
 * Tudo que precisa sobreviver a uma queda - contas, reservas e o estado das
 * transacoes distribuidas (2PC) - fica em UM unico arquivo por agencia, gravado
 * de forma atomica: escreve num arquivo temporario, forca a gravacao em disco
 * (fsync) e so entao troca o nome para o definitivo (rename atomico). Assim, uma
 * mudanca de saldo e a mudanca do estado da transacao sao gravadas juntas, ou
 * nenhuma das duas.
 */
@Component
public class EstadoDuravel {

    record ContaDisco(int id, String nomeAluno, String senha, double saldo, double reservado) {
    }

    record Arquivo(List<ContaDisco> contas,
                           Map<String, Map<String, Object>> coordenacoes,
                           Map<String, Map<String, Object>> participacoes) {
    }

    private final ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private final Path caminho;
    private final Path temporario;

    private final Map<Integer, Conta> contas = new ConcurrentHashMap<>();
    // Partes B e C (2PC): transacoes que esta agencia coordena / em que participa.
    private final Map<String, Map<String, Object>> coordenacoes = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Object>> participacoes = new ConcurrentHashMap<>();

    public EstadoDuravel(AgenciaProperties propriedades) {
        Path pasta = propriedades.getDataDir();
        try {
            Files.createDirectories(pasta);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        this.caminho = pasta.resolve("estado-agencia-" + propriedades.getIdAgencia() + ".json");
        this.temporario = pasta.resolve("estado-agencia-" + propriedades.getIdAgencia() + ".json.tmp");
        carregar();
    }

    public Map<Integer, Conta> getContas() {
        return contas;
    }

    public Map<String, Map<String, Object>> getCoordenacoes() {
        return coordenacoes;
    }

    public Map<String, Map<String, Object>> getParticipacoes() {
        return participacoes;
    }

    private void carregar() {
        try {
            // Um .tmp que sobrou e uma escrita interrompida: nunca foi promovido, descarta.
            Files.deleteIfExists(temporario);
            if (!Files.exists(caminho)) {
                return;
            }
            Arquivo dados = mapper.readValue(Files.readAllBytes(caminho), Arquivo.class);
            if (dados.contas() != null) {
                for (ContaDisco c : dados.contas()) {
                    Conta conta = new Conta(c.id(), c.nomeAluno(), c.senha(), c.saldo());
                    conta.setReservado(c.reservado());
                    contas.put(conta.getId(), conta);
                }
            }
            if (dados.coordenacoes() != null) {
                coordenacoes.putAll(dados.coordenacoes());
            }
            if (dados.participacoes() != null) {
                participacoes.putAll(dados.participacoes());
            }
            System.out.println("[Estado] carregado de " + caminho + ": " + contas.size() + " conta(s), "
                    + coordenacoes.size() + " coordenacao(oes), " + participacoes.size() + " participacao(oes).");
        } catch (IOException e) {
            // Nao inicia com um estado vazio por cima de um arquivo ilegivel: perderia dinheiro.
            throw new UncheckedIOException("Estado duravel ilegivel em " + caminho, e);
        }
    }

    public synchronized void salvar() {
        try {
            List<ContaDisco> listaContas = contas.values().stream()
                    .map(c -> new ContaDisco(c.getId(), c.getNomeAluno(), c.getSenha(), c.getSaldo(), c.getReservado()))
                    .toList();
            Arquivo dados = new Arquivo(listaContas, new HashMap<>(coordenacoes), new HashMap<>(participacoes));
            byte[] bytes = mapper.writeValueAsBytes(dados);

            try (FileChannel canal = FileChannel.open(temporario,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    canal.write(buffer);
                }
                canal.force(true); // fsync: so renomeia depois de estar de fato no disco
            }
            Files.move(temporario, caminho, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
