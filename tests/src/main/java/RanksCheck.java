import de.lovinoes.velocitynetworkchat.Ranks;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.cacheddata.CachedDataManager;
import net.luckperms.api.cacheddata.CachedMetaData;
import net.luckperms.api.model.user.User;
import net.luckperms.api.model.user.UserManager;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.UUID;

/** Ranks come from LuckPerms, and chat works just as well without it. */
public final class RanksCheck {

    public static void main(String[] args) throws Exception {
        UUID admin = UUID.randomUUID();
        UUID plain = UUID.randomUUID();

        Ranks without = new Ranks(false, "-");
        Fakes.expect("no LuckPerms: the fallback, for everything",
                without.prefix(admin) + without.suffix(admin) + without.group(admin), "---");

        CachedMetaData adminMeta = fake(CachedMetaData.class, Map.of("getPrefix", "&c[Admin] ", "getPrimaryGroup", "admin"));
        CachedMetaData plainMeta = fake(CachedMetaData.class, Map.of("getPrimaryGroup", "default"));
        User adminUser = fake(User.class, Map.of("getCachedData", fake(CachedDataManager.class, Map.of("getMetaData", adminMeta))));
        User plainUser = fake(User.class, Map.of("getCachedData", fake(CachedDataManager.class, Map.of("getMetaData", plainMeta))));
        UserManager users = (UserManager) Proxy.newProxyInstance(RanksCheck.class.getClassLoader(),
                new Class<?>[] {UserManager.class}, (proxy, method, arguments) -> method.getName().equals("getUser")
                        ? (arguments[0].equals(admin) ? adminUser : arguments[0].equals(plain) ? plainUser : null) : null);
        Method register = LuckPermsProvider.class.getDeclaredMethod("register", LuckPerms.class);
        register.setAccessible(true);
        register.invoke(null, fake(LuckPerms.class, Map.of("getUserManager", users)));

        Ranks ranks = new Ranks(true, "");
        Fakes.expect("the prefix", ranks.prefix(admin), "&c[Admin] ");
        Fakes.expect("no suffix set", ranks.suffix(admin), "");
        Fakes.expect("the group", ranks.group(admin), "admin");
        Fakes.expect("a player without a prefix", ranks.prefix(plain) + ranks.group(plain), "default");
        Fakes.expect("someone LuckPerms does not have loaded", ranks.prefix(UUID.randomUUID()), "");
        Fakes.finish();
    }

    private static <T> T fake(Class<T> type, Map<String, Object> answers) {
        return type.cast(Proxy.newProxyInstance(RanksCheck.class.getClassLoader(), new Class<?>[] {type},
                (proxy, method, arguments) -> answers.get(method.getName())));
    }

    private RanksCheck() {
    }
}
