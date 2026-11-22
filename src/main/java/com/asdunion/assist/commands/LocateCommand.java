package com.asdunion.assist.commands;

import com.asdunion.assist.modules.LocatorPlayerCoordinateCalculator;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import meteordevelopment.meteorclient.commands.Command;
import net.minecraft.command.CommandSource;
import net.minecraft.text.Text;

/** Private chat command for looking up locator-tracked player coordinates. */
public class LocateCommand extends Command {
    public LocateCommand() {
        super("playerlocate", "Shows a tracked player's overworld and nether coordinates. Only visible to you.",
            "plocate", "player-locate");
    }

    @Override
    public void build(LiteralArgumentBuilder<CommandSource> builder) {
        builder.then(literal("list").executes(context -> {
            LocatorPlayerCoordinateCalculator module = LocatorPlayerCoordinateCalculator.get();
            if (module == null) {
                error("Locator module is not loaded.");
                return SINGLE_SUCCESS;
            }

            var lines = module.listPlayers();
            if (lines.isEmpty()) {
                info("No coordinates have been recorded yet.");
                return SINGLE_SUCCESS;
            }

            info(Text.literal("Tracked players - overworld | nether:"));
            for (String line : lines) info(Text.literal(line));
            return SINGLE_SUCCESS;
        }));

        builder.then(argument("player", StringArgumentType.greedyString()).executes(context -> {
            String name = StringArgumentType.getString(context, "player");
            LocatorPlayerCoordinateCalculator module = LocatorPlayerCoordinateCalculator.get();
            if (module == null) {
                error("Locator module is not loaded.");
                return SINGLE_SUCCESS;
            }

            LocatorPlayerCoordinateCalculator.Visit visit = module.find(name);
            if (visit == null) {
                error("No tracked position found for %s.", name);
                return SINGLE_SUCCESS;
            }

            info(Text.literal(LocatorPlayerCoordinateCalculator.format(visit)));
            return SINGLE_SUCCESS;
        }));
    }
}
