package example;

import java.util.Set;
import java.util.function.Function;

import net.fabricmc.api.ModInitializer;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;

public final class Example implements ModInitializer {
	public static final Item GEM = item("gem", Item::new, new Item.Properties());
	public static final Block LAMP = block("lamp", Block::new, BlockBehaviour.Properties.of().strength(0.5F).lightLevel(state -> 12));
	public static final Block CRUSHER = block("crusher", CrusherBlock::new, BlockBehaviour.Properties.of().strength(1));
	public static final BlockEntityType<CrusherBlockEntity> CRUSHER_ENTITY = Registry.register(
			BuiltInRegistries.BLOCK_ENTITY_TYPE, id("crusher"), new BlockEntityType<>(CrusherBlockEntity::new, Set.of(CRUSHER)));

	@Override
	public void onInitialize() {
	}

	private static Identifier id(String name) {
		return Identifier.fromNamespaceAndPath("example", name);
	}

	private static Item item(String name, Function<Item.Properties, Item> factory, Item.Properties properties) {
		ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, id(name));
		return Registry.register(BuiltInRegistries.ITEM, key, factory.apply(properties.setId(key)));
	}

	private static Block block(String name, Function<BlockBehaviour.Properties, Block> factory, BlockBehaviour.Properties properties) {
		ResourceKey<Block> key = ResourceKey.create(Registries.BLOCK, id(name));
		Block block = Registry.register(BuiltInRegistries.BLOCK, key, factory.apply(properties.setId(key)));
		item(name, settings -> new BlockItem(block, settings), new Item.Properties().useBlockDescriptionPrefix());
		return block;
	}
}
