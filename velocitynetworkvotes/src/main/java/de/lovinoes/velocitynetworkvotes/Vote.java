package de.lovinoes.velocitynetworkvotes;

/** A vote as a vote site sent it. Neither value can be trusted to be what it looks like. */
public record Vote(String service, String username) {

    private static final int MAX_LENGTH = 64;

    public Vote {
        service = clean(service);
        username = clean(username);
    }

    /** One short line without control characters, which is all these ever have to be. */
    private static String clean(String text) {
        String line = text.replaceAll("\\p{Cntrl}", "").strip();
        return line.length() > MAX_LENGTH ? line.substring(0, MAX_LENGTH) : line;
    }
}
