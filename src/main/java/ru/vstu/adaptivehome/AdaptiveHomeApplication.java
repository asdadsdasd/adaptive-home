package ru.vstu.adaptivehome;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.util.Arrays;

/**
 * Программная система адаптивного управления устройствами умного дома.
 *
 * <p>Режимы запуска:
 * <ul>
 *   <li>без аргументов — веб-интерфейс на http://localhost:8080 для запуска экспериментов и просмотра результатов;</li>
 *   <li>{@code --cli=<id пресета или путь к JSON>} — эксперимент из командной строки с выводом таблицы
 *   и сохранением отчёта в каталог data/reports.</li>
 * </ul>
 */
@SpringBootApplication
public class AdaptiveHomeApplication {

    public static void main(String[] args) {
        SpringApplication app = new SpringApplication(AdaptiveHomeApplication.class);
        boolean cli = Arrays.stream(args).anyMatch(a -> a.startsWith("--cli"));
        if (cli) {
            app.setWebApplicationType(WebApplicationType.NONE);
        }
        var context = app.run(args);
        if (cli) {
            System.exit(SpringApplication.exit(context));
        }
    }
}
