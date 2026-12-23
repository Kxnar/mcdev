package heliograph;

import java.util.List;
import java.util.Set;
import java.util.function.Function;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTab;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

/** Machines that run on light. A heliostat catches it, a prism chamber stores and colours it, a kiln uses it. */
public final class Heliograph implements ModInitializer {
	public static final String ID = "heliograph";

	public static final Block HELIOSTAT = block("heliostat", HeliostatBlock::new, metal().noOcclusion());
	public static final Block CHAMBER_FRAME = block("chamber_frame", ChamberFrameBlock::new, metal().noOcclusion());
	public static final Block CHAMBER_GLASS = block("chamber_glass", ChamberGlassBlock::new, BlockBehaviour.Properties.of().strength(1).noOcclusion());
	public static final Block CHAMBER = block("prism_chamber", ChamberBlock::new, metal().noOcclusion().lightLevel(state -> state.getValue(ChamberBlock.FORMED) ? 12 : 0));
	public static final Block KILN = block("kiln", KilnBlock::new, metal().lightLevel(state -> state.getValue(BlockStateProperties.LIT) ? 13 : 0));

	public static final BlockEntityType<HeliostatBlockEntity> HELIOSTAT_ENTITY = entity("heliostat", HeliostatBlockEntity::new, HELIOSTAT);
	public static final BlockEntityType<ChamberBlockEntity> CHAMBER_ENTITY = entity("prism_chamber", ChamberBlockEntity::new, CHAMBER);
	public static final BlockEntityType<KilnBlockEntity> KILN_ENTITY = entity("kiln", KilnBlockEntity::new, KILN);
	public static final MenuType<KilnMenu> KILN_MENU = Registry.register(BuiltInRegistries.MENU, id("kiln"), new MenuType<>(KilnMenu::new, FeatureFlags.VANILLA_SET));

	@Override
	public void onInitialize() {
		Registry.register(BuiltInRegistries.CREATIVE_MODE_TAB, id("machines"), FabricCreativeModeTab.builder()
				.title(Component.translatable("itemGroup.heliograph"))
				.icon(() -> new ItemStack(CHAMBER))
				.displayItems((parameters, output) -> List.of(HELIOSTAT, CHAMBER, CHAMBER_FRAME, CHAMBER_GLASS, KILN).forEach(output::accept))
				.build());
	}

	public static Identifier id(String name) {
		return Identifier.fromNamespaceAndPath(ID, name);
	}

	private static BlockBehaviour.Properties metal() {
		return BlockBehaviour.Properties.of().strength(3, 6).requiresCorrectToolForDrops();
	}

	private static Block block(String name, Function<BlockBehaviour.Properties, Block> factory, BlockBehaviour.Properties properties) {
		ResourceKey<Block> key = ResourceKey.create(Registries.BLOCK, id(name));
		Block block = Registry.register(BuiltInRegistries.BLOCK, key, factory.apply(properties.setId(key)));
		ResourceKey<Item> item = ResourceKey.create(Registries.ITEM, id(name));
		Registry.register(BuiltInRegistries.ITEM, item, new BlockItem(block, new Item.Properties().setId(item).useBlockDescriptionPrefix()));
		return block;
	}

	private static <T extends net.minecraft.world.level.block.entity.BlockEntity> BlockEntityType<T> entity(String name, BlockEntityType.BlockEntitySupplier<T> factory, Block block) {
		return Registry.register(BuiltInRegistries.BLOCK_ENTITY_TYPE, id(name), new BlockEntityType<>(factory, Set.of(block)));
	}
}
