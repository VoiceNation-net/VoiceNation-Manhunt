package com.voicenation.manhunt;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

public final class ManhuntGuiHolder implements InventoryHolder {
    public enum Type {
        ROLE,
        SPECTATOR
    }

    private final Type type;
    private Inventory inventory;

    public ManhuntGuiHolder(Type type) {
        this.type = type;
    }

    public Type type() {
        return type;
    }

    public void inventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
