package fixture;

/** Which clicks the fixture takes from the game, and how many it took. */
public final class Clicks {
	/** "nothing", "clicks", "without delay" as a mod that forgets the delay between uses, or "keys" for reading the keys itself. */
	public static String take = "nothing";
	public static int used, attacked;

	private Clicks() {
	}
}
