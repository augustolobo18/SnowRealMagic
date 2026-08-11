package snownee.snow.compat.modmenu;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;

import me.shedaniel.clothconfig2.api.AbstractConfigEntry;
import me.shedaniel.clothconfig2.api.AbstractConfigListEntry;
import me.shedaniel.clothconfig2.api.Requirement;
import me.shedaniel.clothconfig2.api.ValueHolder;
import me.shedaniel.clothconfig2.gui.ClothConfigScreen;
import me.shedaniel.clothconfig2.gui.entries.IntegerSliderEntry;
import me.shedaniel.clothconfig2.gui.entries.SubCategoryListEntry;
import me.shedaniel.clothconfig2.gui.entries.TooltipListEntry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import snownee.kiwi.config.ClothConfigIntegration;
import snownee.kiwi.config.ConfigHandler;
import snownee.kiwi.config.KiwiConfigManager;
import snownee.kiwi.loader.Platform;
import snownee.snow.SnowCommonConfig;
import snownee.snow.SnowRealMagic;

/**
 * Grants this mod's ModMenu entry the ability to grey out "Repose Angle" and "Smoothing Strength" whenever they
 * cannot affect anything, which Kiwi 26.0.4 cannot do on its own: its annotation set (@Path, @Range, @Listen,
 * @Translation, @GameRestart, @LevelRestart, @PerformanceImpact, @ConfigUI.*) has no enable-if mechanism, and
 * {@code ClothConfigIntegration} never calls Cloth's {@code setRequirement} / {@code setDisplayRequirement}.
 * <p>
 * This relies on how ModMenu resolves config screens: a mod's own {@code modmenu} entrypoint is put into the
 * screen-factory map eagerly, keyed by that mod's id, when ModMenu initializes on the client
 * ({@code ModMenu.onInitializeClient}). Every other mod's {@code getProvidedConfigScreenFactories()} is folded
 * into the same map afterward with {@code Map.putIfAbsent}, which is also what makes returning {@code null} when
 * Cloth Config is absent safe: {@code putIfAbsent} still replaces a key mapped to {@code null}, so Kiwi's own
 * factory takes the slot. Either way this entrypoint wins for {@code snowrealmagic} regardless of load order —
 * it does not need to race Kiwi's factory, only exist.
 */
public class ModMenuCompat implements ModMenuApi {
	/**
	 * The value of {@code accumulation.maxLayers} that switches accumulation to the slope model, mirroring
	 * {@link snownee.snow.Hooks#isUnlimitedAccumulation()}. It is a mode switch wearing a number, which is why the
	 * slider renders it as a word.
	 */
	private static final int UNLIMITED = 9;
	private static final String UNLIMITED_KEY = "snowrealmagic.config.accumulation.maxLayers.unlimited";

	@Override
	public ConfigScreenFactory<?> getModConfigScreenFactory() {
		if (!Platform.isModLoaded("cloth-config")) {
			// null lets ModMenu.getConfigScreenFactory fall back to Kiwi's provided factory via putIfAbsent.
			return null;
		}
		return parent -> decorate(ClothConfigIntegration.create(parent, SnowRealMagic.ID));
	}

	/**
	 * Applies a shared {@link Requirement} to the "Repose Angle" and "Smoothing Strength" sliders so they are
	 * disabled unless Smooth Accumulation is on and Max Layers is 9 — the only combination in which
	 * {@code Hooks.smoothColumn} reads them. Degrades quietly on anything unexpected: a screen shape Kiwi no
	 * longer builds, or a config field Kiwi no longer emits. A config screen that still lets you edit two inert
	 * sliders is strictly better than one that crashes.
	 */
	private static Screen decorate(Screen screen) {
		if (!(screen instanceof ClothConfigScreen clothScreen)) {
			return screen;
		}
		Map<String, AbstractConfigEntry<?>> byKey = new HashMap<>();
		for (List<AbstractConfigEntry<?>> entries : clothScreen.getCategorizedEntries().values()) {
			collect(entries, byKey);
		}

		ConfigHandler handler = KiwiConfigManager.getHandler(SnowCommonConfig.class);
		AbstractConfigEntry<?> smooth = byKey.get(handler.get("accumulation.smoothAccumulation").translation);
		AbstractConfigEntry<?> maxLayers = byKey.get(handler.get("accumulation.maxLayers").translation);
		AbstractConfigEntry<?> repose = byKey.get(handler.get("accumulation.reposeAngle").translation);
		AbstractConfigEntry<?> strength = byKey.get(handler.get("accumulation.smoothingStrength").translation);
		if (smooth == null || maxLayers == null || repose == null || strength == null) {
			return screen;
		}

		Requirement requirement = Requirement.all(
				Requirement.isTrue(asBoolean(smooth)),
				Requirement.isValue(asInteger(maxLayers), UNLIMITED));
		repose.setRequirement(requirement);
		strength.setRequirement(requirement);
		labelUnlimited(maxLayers);
		return screen;
	}

	/**
	 * Renders the top of the Max Layers slider as "Unlimited" instead of 9. Purely a label: the stored value stays 9
	 * and every read site in {@code Hooks} is untouched. The existing text getter is wrapped rather than replaced, so
	 * every other value keeps the formatting Cloth gave it.
	 */
	private static void labelUnlimited(AbstractConfigEntry<?> maxLayers) {
		if (!(maxLayers instanceof IntegerSliderEntry slider)) {
			return;
		}
		Function<Integer, Component> base = slider.getTextGetter();
		if (base == null) {
			return;
		}
		slider.setTextGetter(value -> value == UNLIMITED ? Component.translatable(UNLIMITED_KEY) : base.apply(value));
	}

	/**
	 * Recurses into {@link SubCategoryListEntry#getValue()} — Kiwi groups {@code @Path("accumulation.…")} fields
	 * into a Cloth sub-category, so all four fields this class looks for live there and are absent from the
	 * top-level lists.
	 */
	private static void collect(List<?> entries, Map<String, AbstractConfigEntry<?>> out) {
		for (Object o : entries) {
			if (!(o instanceof AbstractConfigEntry<?> entry)) {
				continue;
			}
			keepTooltipOffTheControl(entry);
			String key = fieldKeyOf(entry);
			if (key != null) {
				out.putIfAbsent(key, entry);
			}
			if (entry instanceof SubCategoryListEntry subCategory) {
				collect(subCategory.getValue(), out);
			}
		}
	}

	/**
	 * Stops a row's tooltip from appearing while the cursor is over that row's own control. Cloth shows the tooltip
	 * whenever the mouse is anywhere in the row and draws it at the cursor, so reaching for a slider or a toggle
	 * covers the very widget being aimed at. Narrowing the hover area to everything *except* the controls leaves the
	 * name and the empty space beside it as the place to read the tooltip from.
	 * <p>
	 * Only the supplier is wrapped, so Cloth's own "this option is disabled" line still shows on a greyed-out row
	 * even over its slider — that one is about the control rather than in the way of it.
	 */
	private static void keepTooltipOffTheControl(AbstractConfigEntry<?> entry) {
		if (!(entry instanceof TooltipListEntry<?> tooltipEntry)) {
			return;
		}
		Supplier<Optional<Component[]>> base = tooltipEntry.getTooltipSupplier();
		if (base == null) {
			return;
		}
		tooltipEntry.setTooltipSupplier(() -> cursorOverControl(entry) ? Optional.empty() : base.get());
	}

	/**
	 * Whether the cursor sits on one of this row's own widgets — its toggle, slider, text box, or reset button. The
	 * position is read from the mouse handler rather than taken as an argument, because Cloth's tooltip supplier is
	 * given none; it is only ever consulted while the row is hovered, so the reading is current.
	 * <p>
	 * A sub-category's children are entries rather than widgets and are filtered out here, which leaves the group
	 * header behaving as it always did.
	 */
	private static boolean cursorOverControl(AbstractConfigEntry<?> entry) {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft == null || minecraft.getWindow() == null) {
			return false;
		}
		double x = minecraft.mouseHandler.getScaledXPos(minecraft.getWindow());
		double y = minecraft.mouseHandler.getScaledYPos(minecraft.getWindow());
		for (GuiEventListener child : entry.children()) {
			if (child instanceof AbstractWidget widget && widget.visible && widget.isMouseOver(x, y)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * The translation key backing an entry's field name, or {@code null} when it cannot be recovered. Kiwi builds
	 * every field name as a translatable component, falling back to {@code KUtil.friendlyText} only for a key
	 * absent from the lang file — which none of the four fields this class looks for are, so the translatable
	 * branch is the one that runs.
	 */
	private static String fieldKeyOf(AbstractConfigEntry<?> entry) {
		if (!(entry instanceof AbstractConfigListEntry<?> listEntry)) {
			return null;
		}
		Component fieldName = listEntry.getFieldName();
		if (fieldName.getContents() instanceof TranslatableContents translatable) {
			return translatable.getKey();
		}
		return null;
	}

	@SuppressWarnings("unchecked")
	private static ValueHolder<Boolean> asBoolean(AbstractConfigEntry<?> entry) {
		return (ValueHolder<Boolean>) entry;
	}

	@SuppressWarnings("unchecked")
	private static ValueHolder<Integer> asInteger(AbstractConfigEntry<?> entry) {
		return (ValueHolder<Integer>) entry;
	}
}