package prismly;

/** Entry point: reads configuration from environment variables and starts the server. */
public final class Main {
    private Main() {}

    public static void main(String[] args) throws Exception {
        Config cfg = Config.fromEnv();
        Server server = Server.start(cfg);
        AdminStore a = server.admin();
        if (a.wasCreatedNow() && a.generatedPassword() != null) {
            System.out.println("============================================================");
            System.out.println(" Prismly admin account created");
            System.out.println("   username: " + a.username());
            System.out.println("   password: " + a.generatedPassword());
            System.out.println(" Shown only once. Change it from the Account tab.");
            System.out.println("============================================================");
        }
        System.out.println("Prismly is running at http://" + (cfg.bind().equals("0.0.0.0") ? "localhost" : cfg.bind()) + ":" + server.port());
        Runtime.getRuntime().addShutdownHook(new Thread(server::close));
        Thread.currentThread().join();
    }
}
