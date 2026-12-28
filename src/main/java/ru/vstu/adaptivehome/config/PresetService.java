package ru.vstu.adaptivehome.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Хранилище пресетов: встроенные (в ресурсах приложения) и пользовательские (JSON-файлы в рабочем каталоге).
 */
@Service
public class PresetService {

    private final ObjectMapper mapper;
    private final Path userDir;

    public PresetService(ObjectMapper mapper, @Value("${adaptive-home.presets-dir:data/presets}") String dir) {
        this.mapper = mapper;
        this.userDir = Path.of(dir);
    }

    public record PresetEntry(HomeConfig config, boolean builtIn) {
    }

    public List<PresetEntry> list() {
        List<PresetEntry> out = new ArrayList<>();
        for (HomeConfig c : builtIn()) {
            out.add(new PresetEntry(c, true));
        }
        if (Files.isDirectory(userDir)) {
            try (Stream<Path> files = Files.list(userDir)) {
                files.filter(p -> p.toString().endsWith(".json")).sorted().forEach(p -> {
                    try {
                        out.add(new PresetEntry(mapper.readValue(p.toFile(), HomeConfig.class), false));
                    } catch (IOException e) {
                        // повреждённый пользовательский файл пропускается
                    }
                });
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return out;
    }

    public Optional<PresetEntry> find(String id) {
        return list().stream().filter(e -> e.config().id().equals(id)).findFirst();
    }

    public List<HomeConfig> builtIn() {
        List<HomeConfig> out = new ArrayList<>();
        try (InputStream idx = new ClassPathResource("presets/index.txt").getInputStream()) {
            for (String name : new String(idx.readAllBytes(), StandardCharsets.UTF_8).split("\\R")) {
                if (name.isBlank()) {
                    continue;
                }
                try (InputStream in = new ClassPathResource("presets/" + name.trim()).getInputStream()) {
                    out.add(mapper.readValue(in, HomeConfig.class));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    /** Сохранить пользовательский пресет; идентификатор формируется из названия, если не задан. */
    public HomeConfig save(HomeConfig cfg) throws IOException {
        String id = cfg.id();
        boolean clashesBuiltIn = builtIn().stream().anyMatch(b -> b.id().equals(cfg.id()));
        if (id == null || id.isBlank() || clashesBuiltIn) {
            id = "user-" + slug(cfg.name()) + "-" + Long.toString(System.currentTimeMillis() % 1_000_000, 36);
        }
        HomeConfig saved = cfg.withIdentity(id, cfg.name());
        Files.createDirectories(userDir);
        mapper.writerWithDefaultPrettyPrinter().writeValue(userDir.resolve(id + ".json").toFile(), saved);
        return saved;
    }

    public boolean delete(String id) throws IOException {
        if (!id.matches("[a-zA-Z0-9_\\-]+")) {
            return false;
        }
        return Files.deleteIfExists(userDir.resolve(id + ".json"));
    }

    private static String slug(String name) {
        String translit = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
        translit = translit.replaceAll("(^-+|-+$)", "");
        return translit.isEmpty() ? "preset" : translit;
    }
}
