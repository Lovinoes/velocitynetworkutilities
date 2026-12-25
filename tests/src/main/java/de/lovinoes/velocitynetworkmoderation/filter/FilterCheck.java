package de.lovinoes.velocitynetworkmoderation.filter;

import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The shipped word list against what it must catch, and far more importantly, what it must not.
 * Categories are read exactly as the plugin reads them, enabled switch included.
 */
public final class FilterCheck {

    private static int failures = 0;
    private static final System.Logger LOG = System.getLogger("test");

    public static void main(String[] args) throws Exception {
        Map<String, Object> root = load();
        WordFilter filter = compile(root, false);
        WordFilter strict = compile(root, true);
        System.out.println("   compiled " + filter.size() + " entries (" + strict.size() + " with mild on)");

        System.out.println("== caught");
        String[] caught = {
                // profanity
                "fuck", "FUCK you", "fuuuuuck", "f.u.c.k", "f u c k", "f_u_c_k", "fück", "motherfucker",
                "fucking hell", "&cfuck", "<red>fuck</red>", "f​uck", "ｆｕｃｋ", "fvck",
                "fcuk", "phuck", "fuccboi", "fck", "fcking", "fuk", "fukin", "stfu", "gtfo", "mofo",
                "fick dich", "fickdich", "ficken", "gefickt", "verfickte", "abgefuckt",
                // insults
                "you bitch", "biiitch", "b1tch", "son of a bitch", "a$$hole", "4sshole", "you asshole!",
                "bastard", "dumbass", "jackass", "dickhead", "cunt", "сunt", "twat", "wanker",
                "tosser", "douchebag", "scumbag", "whore", "slut", "thot", "retard", "retarded", "cuck",
                "nonce", "pedo", "du hurensohn", "Hurensöhne", "hure", "arschloch", "Arschgeige", "wichser",
                "wixxer", "missgeburt", "spast", "spasti", "schlampe", "fotze", "nutte", "drecksau",
                "schwanzlutscher",
                // slurs
                "n1gger", "n i g g e r", "nigga", "niggas", "neger", "coon", "faggot", "fag", "dyke",
                "tranny", "shemale", "chink", "ching chong", "gook", "spic", "wetback", "beaner", "kike",
                "paki", "raghead", "towelhead", "schwuchtel", "tunte", "kanake", "polacke", "schlitzauge",
                "judensau", "sand nigger",
                // sexual
                "porn", "p0rn", "pornhub", "porno", "blowjob", "handjob", "dildo", "cum", "cumshot", "jizz",
                "creampie", "gangbang", "masturbate", "masturbating", "jerk off", "jerkoff", "fap",
                "orgasm", "horny", "anal", "pussy", "cock", "cocksucker", "clit", "tits", "titten", "boobs",
                "milf", "hentai", "nudes", "rape", "rapist", "vergewaltigt",
                // self-harm
                "kys", "k y s", "kill yourself", "kill urself", "killyourself", "kill your self",
                "kill yo self", "hang yourself", "neck yourself", "drink bleach", "slit your wrists",
                "häng dich auf", "haeng dich auf", "bring dich um", "töte dich", "geh sterben",
                // extremism
                "heil hitler", "HEIL  HITLER", "heilhitler", "sieg heil", "1488", "white power",
                "gas the jews", "juden raus", "ausländer raus", "auslaender raus", "blut und boden",
        };
        int missed = 0;
        for (String message : caught) {
            if (filter.check(message).isClean()) {
                failures++;
                missed++;
                System.out.println(" FAIL missed: " + message);
            }
        }
        System.out.println("   " + (caught.length - missed) + " of " + caught.length + " caught");

        System.out.println("== everyday conversation is left alone");
        String[] clean = {
                // everyday swearing, which is exactly what "mild" being off is for
                "this is shit", "oh shit I died", "holy shit", "bullshit", "damn it", "goddamn creepers",
                "that's crap", "I'm pissed", "wtf was that", "bloody hell", "what the hell", "omg",
                "scheiße", "so ein Scheiß", "Scheisse, ich bin gestorben", "Kacke", "verdammt nochmal",
                "Mist", "Mist!", "so ein Mist", "Hölle", "verflucht",
                // ordinary English
                "Hello, how are you?", "gg", "gg wp", "ez", "lol", "lmao", "brb", "afk", "ty", "np",
                "I have a pass to class at 3", "the grass is green", "can you pass the glass",
                "compass", "embassy", "ambassador", "assassin", "assume", "assist", "assassination",
                "massive", "passive mobs", "harass", "sassy", "bass", "classic", "classroom", "passion",
                "Essex", "Sussex", "Middlesex", "sextant", "Scunthorpe", "shiitake mushrooms",
                "therapist", "grape", "drape", "scrape", "trapeze", "rapeseed", "grapefruit",
                "cocktail", "peacock", "cockpit", "Hancock", "cockroach", "cocoa beans", "coconut",
                "Dickens", "dickie", "raccoon", "tycoon", "cocoon", "spice", "spicy", "Pakistan",
                "Japan", "skills", "skyscraper", "analysis", "analyze", "banal", "canal", "document",
                "cucumber", "circumstance", "cumulative", "titanic", "title", "titmouse", "Titan",
                "button", "butter", "hello", "shell", "shellfish", "Mississippi", "fickle",
                "Wankel engine", "retardant", "hurry", "hurray", "Hurricane", "snigger", "sniggering",
                "niggardly", "Negev", "Nigeria", "Niger", "negotiate", "Polka", "hitler was a dictator",
                "heil", "sieg", "white", "power", "blood", "soil", "Fukushima", "Fukuoka", "Phuket",
                "nutter", "nuts", "document the cumulative", "grasshopper", "scrap",
                "shuttle", "shitake", "Dyke Road? no", "horn", "thorny", "boob tube? no", "jerk",
                "jerky", "rapid", "rapper", "drapery", "Kiki", "spick and span", "yiddish",
                "Hitchcock", "shuttlecock", "cumin", "cumbersome", "pussycat", "pussywillow",
                "Scunthorpe United", "anally? no", "cockney", "cocky", "tits? no",
                "Tom & Jerry", "R&B", "you & me", "rock&roll", "I a m here", "a b c d", "u r a b",
                "g g", "leet 1337", "my score is 14 and 88", "1488 blocks? no",
                // Minecraft talk
                "the skeleton shot me", "craft a shulker box", "i need lapis", "go to spawn",
                "build a basement", "glass pane", "grass block", "nether portal", "Titan's armor",
                "passive farm", "assault", "class of 2026", "wither skull", "cocoa farm",
                "can you trade with the villager", "my pickaxe broke", "I'm going to the end",
                "kill the ender dragon", "kill yourself? no", "kill the wither", "hang the painting",
                "drink the potion", "bleach", "neck", "slit", "wrist",
                // ordinary German
                "Hallo, wie geht's?", "Das ist dick", "dicke Luft", "Dicker Baum", "ein dickes Buch",
                "Schiffe versenken", "Fichte", "ficus", "Wichtel", "wichtig", "Arsenal", "Arschbombe",
                "Bastei", "kanal", "Kanada", "Polen", "Negerkuss? no", "Spaß", "spass", "Spaten",
                "Spastik", "Hure? no", "Schwanz", "der Hund wedelt mit dem Schwanz", "Muschel",
                "Transport", "Transformator", "Tunnel", "Dreck", "Dreckswetter", "Sack", "Drecksack? no",
                "Mistgabel", "Schlamm", "schlampig", "Nuss", "Nutella", "Heilung", "heil geblieben",
                "Sieger", "Blut", "Boden", "Deutschland", "Ausländer", "raus", "Juden", "sterben",
                "ich geh schlafen", "bring mich um 8 nach Hause", "töten", "Häng das Bild auf",
                "hör auf", "Gefickt? no", "Anal? no", "Titel", "Tittenhausen? no", "Kacheln",
                "Kakao", "Fickende? no", "Neger? no", "Rapsöl", "Rapper", "Fahrrad",
        };
        int flagged = 0;
        int checked = 0;
        for (String message : clean) {
            if (message.endsWith("? no")) {
                continue;
            }
            checked++;
            WordFilter.Result result = filter.check(message);
            if (!result.isClean()) {
                failures++;
                flagged++;
                System.out.println(" FAIL false positive: \"" + message + "\" hit "
                        + result.hits().stream().map(WordFilter.Hit::entry).toList());
            }
        }
        System.out.println("   " + (checked - flagged) + " of " + checked + " left alone");

        System.out.println("== mild, when switched on");
        expect("off by default: shit passes", filter.check("oh shit").isClean(), true);
        expect("switched on: shit is starred", censor(strict, "oh shit"), "oh ****");
        expect("switched on: scheiße is starred", censor(strict, "so eine Scheiße"), "so eine *******");
        expect("switched on: still not punished", strict.check("shit").counts(), false);
        expect("switched on: Mist is still fine", strict.check("so ein Mist").isClean(), true);
        expect("switched on: shiitake is still fine", strict.check("shiitake").isClean(), true);

        System.out.println("== censoring");
        expect("censors in place", censor(filter, "you are a bitch lol"), "you are a ***** lol");
        expect("keeps spaces and other words", censor(filter, "fuck this bitch"), "**** this *****");
        expect("masks the disguise too", censor(filter, "f.u.c.k off"), "******* off");
        expect("masks letters typed apart, keeping the spaces", censor(filter, "hi f u c k"), "hi * * * *");
        expect("a colour code before a word is kept, the word masked", censor(filter, "&cfuck"), "&c****");
        expect("a colour code inside a word is masked with it", censor(filter, "fu&cck"), "******");
        expect("leaves the tags around a word", censor(filter, "<red>fuck</red>"), "<red>****</red>");
        expect("surrogate pairs count as one character",
                censor(filter, "𝐟𝐮𝐜𝐤 x"), "**** x");
        expect("mild words are left in a censored message", censor(filter, "fuck this shit"), "**** this shit");
        expect("a clean message is untouched", censor(filter, "hello there"), "hello there");
        expect("a prefix entry stars the whole word", censor(filter, "you wanker"), "you ******");
        expect("a hit inside a longer word stars all of it", censor(filter, "motherfucker!"), "************!");
        expect("widening stops at punctuation", censor(filter, "lol,fuck"), "lol,****");
        expect("stretched letters and an ending are starred together", censor(filter, "ok fuuuucking hell"), "ok ********** hell");
        expect("an empty mask removes the word", WordFilter.censor("a fuck b", filter.check("a fuck b").hits(), ""),
                "a  b");

        System.out.println("== categories");
        expect("a slur blocks", filter.check("n1gger").blocks(), true);
        expect("profanity censors", filter.check("fuck").blocks(), false);
        expect("profanity does not count", filter.check("fuck").counts(), false);
        expect("an insult counts", filter.check("bitch").counts(), true);
        expect("both named", filter.check("fuck bitch").categories(), List.of("profanity", "insults"));
        expect("a mixed message blocks if any part blocks", filter.check("fuck kys").blocks(), true);
        expect("self-harm blocks", filter.check("kill yourself").blocks(), true);
        expect("extremism blocks", filter.check("sieg heil").blocks(), true);
        expect("sexual censors", filter.check("porn").blocks(), false);

        System.out.println("== entries");
        WordFilter.Category custom = new WordFilter.Category("custom", WordFilter.Action.CENSOR, true,
                List.of("regex:\\bred ?stone\\b", "*", "   ", "regex:(", "regex:a*", "badword", "BadWord",
                        "two words"));
        WordFilter own = WordFilter.compile(List.of(custom), List.of(), LOG);
        expect("junk entries are skipped, duplicates merged", own.size(), 4);
        expect("a regex entry works", own.check("red stone").isClean(), false);
        expect("a regex that matches nothing does not flag everything", own.check("hello").isClean(), true);
        expect("case-insensitive entries", own.check("BADWORD").isClean(), false);
        expect("phrases work", own.check("two   words").isClean(), false);
        expect("and written together", own.check("twowords").isClean(), false);
        expect("but not across other words", own.check("two more words").isClean(), true);

        WordFilter.Category slow = new WordFilter.Category("slow", WordFilter.Action.BLOCK, true,
                // The backreference stops Java from memoising, so without the clock this runs for
                // minutes on a couple of hundred characters.
                List.of("regex:(a*)*\\1b"));
        WordFilter evil = WordFilter.compile(List.of(slow), List.of(), LOG);
        long started = System.nanoTime();
        evil.check("a".repeat(80) + "c");
        long ms = (System.nanoTime() - started) / 1_000_000;
        expect("a catastrophic regex gives up quickly (" + ms + "ms)", ms < 1000, true);
        started = System.nanoTime();
        evil.check("a".repeat(80) + "c");
        ms = (System.nanoTime() - started) / 1_000_000;
        expect("and is switched off afterwards (" + ms + "ms)", ms < 50, true);

        System.out.println("== worst case speed");
        String longMessage = "s".repeat(120) + " " + "a".repeat(120) + "$".repeat(10);
        started = System.nanoTime();
        for (int i = 0; i < 1000; i++) {
            filter.check(longMessage);
        }
        ms = (System.nanoTime() - started) / 1_000_000;
        expect("1000 worst-case 256 character messages in under 30s (" + ms + "ms)", ms < 30_000, true);
        StringBuilder mixed = new StringBuilder();
        for (int i = 0; i < 64; i++) {
            mixed.append("f.u ");
        }
        started = System.nanoTime();
        for (int i = 0; i < 1000; i++) {
            filter.check(mixed.toString());
        }
        ms = (System.nanoTime() - started) / 1_000_000;
        expect("1000 messages of scattered letters in under 30s (" + ms + "ms)", ms < 30_000, true);

        System.out.println(failures == 0 ? "\nALL OK" : "\n" + failures + " FAILED");
        if (failures > 0) {
            throw new AssertionError(failures + " failed");
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> load() throws Exception {
        try (InputStream in = Files.newInputStream(Path.of("velocitynetworkmoderation/src/main/resources/filter.yml"))) {
            return new Yaml().load(in);
        }
    }

    /** As the plugin reads it; {@code forceMild} switches the mild category on. */
    @SuppressWarnings("unchecked")
    private static WordFilter compile(Map<String, Object> root, boolean forceMild) {
        List<WordFilter.Category> categories = new ArrayList<>();
        Map<String, Object> sections = (Map<String, Object>) root.get("categories");
        for (Map.Entry<String, Object> entry : sections.entrySet()) {
            Map<String, Object> section = (Map<String, Object>) entry.getValue();
            boolean enabled = !Boolean.FALSE.equals(section.get("enabled"))
                    || (forceMild && entry.getKey().equals("mild"));
            if (!enabled) {
                continue;
            }
            categories.add(new WordFilter.Category(entry.getKey(),
                    "block".equals(section.get("action")) ? WordFilter.Action.BLOCK : WordFilter.Action.CENSOR,
                    (Boolean) section.get("counts"), (List<String>) section.get("words")));
        }
        return WordFilter.compile(categories, (List<String>) root.get("allowed"), LOG);
    }

    private static String censor(WordFilter filter, String message) {
        return WordFilter.censor(message, filter.check(message).hits(), "*");
    }

    private static void expect(String what, Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) {
            failures++;
            System.out.println(" FAIL " + what + ": expected " + expected + ", got " + actual);
        } else {
            System.out.println("   ok " + what);
        }
    }

    private FilterCheck() {
    }
}
