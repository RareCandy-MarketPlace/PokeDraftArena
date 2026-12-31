package com.rarecandy.pokedraft.command;

import com.mojang.brigadier.CommandDispatcher;
import com.rarecandy.rarecandyapi.command.CommandRegistry;
import net.minecraft.commands.CommandSourceStack;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;

class TournamentCommandRegistrationTest {

    @Test
    void admiralCommandRegistersCleanlyOnDispatcher() {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        CommandRegistry.register(
                dispatcher,
                null,
                TournamentCommand::registerArgumentTypes,
                TournamentCommand.class);
        assertNotNull(dispatcher.getRoot().getChild("pokedraft"));
        assertNotNull(dispatcher.getRoot().getChild("draft"));
        assertNotNull(dispatcher.getRoot().getChild("pd"));
    }
}
