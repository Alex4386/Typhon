package me.alex4386.typhon.fabric;

import me.alex4386.typhon.core.products.Breathing;

import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.equipment.Equippable;

/**
 * The respirators (products plan P9, decision D30): the mod's own {@code typhon:dust_mask} and
 * {@code typhon:gas_mask}, worn on the head. In vanilla-compatibility mode none is registered: the datapack's
 * recipes make the same respirators from vanilla items with item components, marked in their custom data
 * ({@link Breathing#ITEM_KIND}). Both kinds keep their wear in the custom data ({@link Breathing#ITEM_WEAR}) and
 * show it as damage; blows to the wearer do not wear them (the equippable's {@code damage_on_hurt} is off). Server
 * thread only.
 */
public final class TyphonItems {
    private TyphonItems() {}

    public static Item dustMask, gasMask;

    /** Registers the items; nothing in the mode. Called once from the mod's init. */
    static void register() {
        if (TyphonBlocks.VANILLA_COMPATIBILITY) return;
        dustMask = item(Breathing.KIND_DUST_MASK, Breathing.DUST_MASK_DAMAGE);
        gasMask = item(Breathing.KIND_GAS_MASK, Breathing.GAS_MASK_DAMAGE);
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.TOOLS_AND_UTILITIES).register(out -> {
            out.accept(dustMask);
            out.accept(gasMask);
        });
    }

    private static Item item(String name, int damage) {
        ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath(TyphonMod.MOD_ID, name));
        return Registry.register(BuiltInRegistries.ITEM, key, new Item(new Item.Properties().setId(key).durability(damage)
                .component(DataComponents.EQUIPPABLE, Equippable.builder(EquipmentSlot.HEAD).setDamageOnHurt(false).build())));
    }

    /** What a stack on the head is as a respirator. */
    public static Breathing.Respirator respirator(ItemStack stack) {
        if (stack.isEmpty()) return Breathing.Respirator.NONE;
        if (dustMask != null && stack.is(dustMask)) return Breathing.Respirator.DUST_MASK;
        if (gasMask != null && stack.is(gasMask)) return Breathing.Respirator.GAS_MASK;
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) return Breathing.Respirator.NONE;
        return Breathing.respirator(data.copyTag().getCompoundOrEmpty(Breathing.ITEM_DATA).getStringOr(Breathing.ITEM_KIND, ""));
    }

    /** The share of its life a respirator has used. */
    public static double wear(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        return data == null ? 0 : data.copyTag().getCompoundOrEmpty(Breathing.ITEM_DATA).getDoubleOr(Breathing.ITEM_WEAR, 0);
    }

    /**
     * Adds wear to the respirator a living entity wears and shows it as damage. A dust mask that is used up
     * breaks; a gas mask keeps its face piece, its spent cartridge shown one point short of breaking.
     */
    public static void wear(ServerLevel level, LivingEntity wearer, ItemStack stack, Breathing.Respirator kind, double add) {
        if (!(add > 0)) return;
        double wear = wear(stack) + add;
        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> {
            CompoundTag ours = tag.getCompoundOrEmpty(Breathing.ITEM_DATA);
            ours.putDouble(Breathing.ITEM_WEAR, wear);
            tag.put(Breathing.ITEM_DATA, ours);
        });
        int max = stack.getMaxDamage();
        if (max <= 0) return;
        if (kind == Breathing.Respirator.DUST_MASK && wear >= 1) {
            wearer.onEquippedItemBroken(stack, EquipmentSlot.HEAD);
            stack.shrink(1);
            return;
        }
        stack.setDamageValue((int) Math.min(max - 1, Math.floor(wear * max)));
    }
}
