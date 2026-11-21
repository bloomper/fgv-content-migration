package nu.fgv.migration;

import nu.fgv.migration.apps.Applier;
import nu.fgv.migration.archive.Inventory;
import nu.fgv.migration.propose.MediaProposers;
import nu.fgv.migration.propose.SpexarkivetProposer;
import nu.fgv.migration.propose.SpexipediaProposer;
import nu.fgv.migration.wiki.WikiProposer;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;

import java.util.List;

/**
 * The content migration from FGV's file archive and the old MediaWiki into the applications (content-import.md, 6).
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class MigrationApplication {

    static final String USAGE = """
            Usage:
              inventory                     walk the archive, hash every file (work/inventory.tsv)
              propose <proposal>…           write work/proposals/<proposal>.json; proposals:
                                            spexipedia, spexipedia-wiki, archive, archive-wiki, spexify,
                                            spexify-wiki, spexflix, spexgram, or all
              try <proposal>                send a proposal as a dry run (work/results/<proposal>-dry-run.json)
              apply <proposal>              send a proposal (work/results/<proposal>.json, work/ids/<app>.json)
              forget <app> <source prefix>  remove what an import made and nobody has published or changed
              coverage                      a dry run of the folder rules: where every archive file would go, or why
                                            not (work/coverage.md, work/coverage.tsv)
              report                        what the proposals hold and the archive files no rule places
            Apply spexipedia and spexipedia-wiki first: the others refer to its numbers.""";

    static void main(final String[] args) {
        System.exit(SpringApplication.exit(SpringApplication.run(MigrationApplication.class, args)));
    }

    @Bean
    CommandLineRunner run(final Inventory inventory, final SpexipediaProposer spexipedia, final WikiProposer wiki,
                          final SpexarkivetProposer archive, final MediaProposers media, final Applier applier, final Report report,
                          final Coverage coverage) {
        return args -> {
            final String command = args.length == 0 ? "" : args[0];

            switch (command) {
                case "inventory" -> inventory.run();
                case "propose" -> {
                    final List<String> names = args.length == 2 && "all".equals(args[1])
                            ? List.of("spexipedia", "spexipedia-wiki", "archive", "archive-wiki", "spexify", "spexify-wiki", "spexflix", "spexgram")
                            : List.of(args).subList(1, args.length);

                    for (final String name : names) {
                        applier.save(switch (name) {
                            case "spexipedia" -> spexipedia.propose();
                            case "spexipedia-wiki" -> wiki.propose();
                            case "spexify-wiki" -> wiki.proposeAll().spexify();
                            case "archive-wiki" -> wiki.proposeAll().archive();
                            case "archive" -> archive.propose();
                            case "spexify" -> media.spexify();
                            case "spexflix" -> media.spexflix();
                            case "spexgram" -> media.spexgram();
                            default -> throw new IllegalArgumentException("No proposal " + name + "\n" + USAGE);
                        });
                    }
                }
                case "try", "apply" -> {
                    if (args.length != 2) {
                        throw new IllegalArgumentException(USAGE);
                    }
                    applier.apply(args[1], "try".equals(command));
                }
                case "forget" -> {
                    if (args.length != 3 || args[2].isBlank()) {
                        throw new IllegalArgumentException(USAGE);
                    }
                    System.out.println("Removed " + applier.forget(args[1], args[2]));
                }
                case "coverage" -> coverage.run();
                case "report" -> report.run();
                default -> System.err.println(USAGE);
            }
        };
    }
}
