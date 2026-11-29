package org.cloudburstmc.proxypass.network.bedrock.session;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import lombok.*;
import lombok.extern.log4j.Log4j2;
import org.cloudburstmc.nbt.NBTOutputStream;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.nbt.NbtMapBuilder;
import org.cloudburstmc.nbt.util.stream.LittleEndianDataOutputStream;
import org.cloudburstmc.protocol.bedrock.BedrockSession;
import org.cloudburstmc.protocol.bedrock.data.BlockPropertyData;
import org.cloudburstmc.protocol.bedrock.data.biome.BiomeDefinitionData;
import org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.SimpleItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.inventory.CreativeItemData;
import org.cloudburstmc.protocol.bedrock.data.inventory.CreativeItemGroup;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
import org.cloudburstmc.protocol.bedrock.packet.*;
import org.cloudburstmc.protocol.common.DefinitionRegistry;
import org.cloudburstmc.protocol.common.PacketSignal;
import org.cloudburstmc.protocol.common.SimpleDefinitionRegistry;
import org.cloudburstmc.proxypass.Configuration;
import org.cloudburstmc.proxypass.ProxyPass;
import org.cloudburstmc.proxypass.network.bedrock.util.ItemDefinitionRegistries;
import org.cloudburstmc.proxypass.network.bedrock.util.NbtBlockDefinitionRegistry;
import org.cloudburstmc.proxypass.network.bedrock.util.RecipeUtils;

import javax.annotation.Nullable;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.*;
import java.util.stream.Collectors;

@Log4j2
@RequiredArgsConstructor
@SuppressWarnings("deprecation")
public class DownstreamPacketHandler implements BedrockPacketHandler {

    private final BedrockSession session;
    private final ProxyPlayerSession player;
    private final ProxyPass proxy;

    private final List<NbtMap> entityProperties = new ArrayList<>();
    private Long localPlayerUniqueId;

    @Override
    public PacketSignal handle(AvailableEntityIdentifiersPacket packet) {
        proxy.saveNBT("entity_identifiers", packet.getIdentifiers());
        return PacketSignal.UNHANDLED;
    }

    // Before 1.21.80 (protocol 800), sent when client-side chunk generation is on
    @Override
    public PacketSignal handle(CompressedBiomeDefinitionListPacket packet) {
        proxy.saveNBT("biome_definitions_full", packet.getDefinitions());
        return PacketSignal.UNHANDLED;
    }

    @Override
    public PacketSignal handle(BiomeDefinitionListPacket packet) {
        if (packet.getDefinitions() != null) {
            // Before 1.21.80 (protocol 800), sent when client-side chunk generation is off
            proxy.saveNBT("biome_definitions", packet.getDefinitions());
        }

        if (packet.getBiomes() != null) {
            Map<String, BiomeDefinitionData> definitions = packet.getBiomes().getDefinitions();

            // In full, with the client-side chunk generation data the stripped copy leaves out
            proxy.saveJson("biome_definitions.json", definitions);

            Map<String, BiomeDefinitionData> strippedDefinitions = new LinkedHashMap<>();
            definitions.forEach((id, data) -> strippedDefinitions.put(id, new BiomeDefinitionData(
                    data.getId(), data.getTemperature(), data.getDownfall(), data.getFoliageSnow(), data.getDepth(),
                    data.getScale(), data.getMapWaterColor(), data.isRain(), data.getTags(), null))
            );

            proxy.saveJson("stripped_biome_definitions.json", strippedDefinitions);
        }

        return PacketSignal.UNHANDLED;
    }

    @Override
    public PacketSignal handle(StartGamePacket packet) {
        this.localPlayerUniqueId = packet.getUniqueEntityId();

        if (ProxyPass.CODEC.getProtocolVersion() < 776) {
            List<DataEntry> itemData = new ArrayList<>();

            LinkedHashMap<String, Integer> legacyItems = new LinkedHashMap<>();
            LinkedHashMap<String, Integer> legacyBlocks = new LinkedHashMap<>();

            for (ItemDefinition entry : packet.getItemDefinitions()) {
                if (entry.getRuntimeId() > 255) {
                    legacyItems.putIfAbsent(entry.getIdentifier(), entry.getRuntimeId());
                } else {
                    String id = entry.getIdentifier();
                    if (id.contains(":item.")) {
                        id = id.replace(":item.", ":");
                    }

                    if (entry.getRuntimeId() > 0) {
                        legacyBlocks.putIfAbsent(id, entry.getRuntimeId());
                    } else {
                        legacyBlocks.putIfAbsent(id, 255 - entry.getRuntimeId());
                    }
                }

                itemData.add(new DataEntry(entry.getIdentifier(), entry.getRuntimeId(), -1, false));
                ProxyPass.legacyIdMap.put(entry.getRuntimeId(), entry.getIdentifier());
            }

            DefinitionRegistry<ItemDefinition> itemDefinitions = SimpleDefinitionRegistry.<ItemDefinition>builder()
                    .addAll(packet.getItemDefinitions())
                    .add(new SimpleItemDefinition("minecraft:empty", 0, false))
                    .build();

            this.session.getPeer().getCodecHelper().setItemDefinitions(itemDefinitions);
            player.getUpstream().getPeer().getCodecHelper().setItemDefinitions(itemDefinitions);

            itemData.sort(Comparator.comparing(o -> o.name));

            proxy.saveJson("legacy_block_ids.json", sortMap(legacyBlocks));
            proxy.saveJson("legacy_item_ids.json", sortMap(legacyItems));
            proxy.saveJson("runtime_item_states.json", itemData);
        }

        DefinitionRegistry<BlockDefinition> registry = packet.isBlockNetworkIdsHashed() ? this.proxy.getBlockDefinitionsHashed() : this.proxy.getBlockDefinitions();
        this.session.getPeer().getCodecHelper().setBlockDefinitions(registry);
        player.getUpstream().getPeer().getCodecHelper().setBlockDefinitions(registry);

        NbtMapBuilder blockProperties = NbtMap.builder();
        for (BlockPropertyData property : packet.getBlockProperties()) {
            blockProperties.putCompound(property.getName(), property.getProperties());
        }

        proxy.saveCompressedNBT("data_driven_blocks", blockProperties.build());

        return PacketSignal.UNHANDLED;
    }

    @Override
    public PacketSignal handle(ResourcePacksInfoPacket packet) {
        if (!this.proxy.getConfiguration().getPackets().isIgnoreResourcePacks()) {
            return PacketSignal.UNHANDLED;
        }

        ResourcePacksInfoPacket stripped = new ResourcePacksInfoPacket();
        stripped.setHasAddonPacks(packet.isHasAddonPacks());
        stripped.setScriptingEnabled(packet.isScriptingEnabled());
        stripped.setForcingServerPacksEnabled(packet.isForcingServerPacksEnabled());
        stripped.setWorldTemplateId(packet.getWorldTemplateId());
        stripped.setWorldTemplateVersion(packet.getWorldTemplateVersion());
        stripped.setVibrantVisualsForceDisabled(packet.isVibrantVisualsForceDisabled());
        this.player.getUpstream().sendPacket(stripped);
        return PacketSignal.HANDLED;
    }

    @Override
    public PacketSignal handle(ResourcePackStackPacket packet) {
        if (!this.proxy.getConfiguration().getPackets().isIgnoreResourcePacks()) {
            return PacketSignal.UNHANDLED;
        }

        ResourcePackStackPacket stripped = new ResourcePackStackPacket();
        stripped.setGameVersion(packet.getGameVersion());
        stripped.getExperiments().addAll(packet.getExperiments());
        stripped.setExperimentsPreviouslyToggled(packet.isExperimentsPreviouslyToggled());
        stripped.setHasEditorPacks(packet.isHasEditorPacks());
        this.player.getUpstream().sendPacket(stripped);
        return PacketSignal.HANDLED;
    }

    @Override
    public PacketSignal handle(UpdatePlayerGameTypePacket packet) {
        if (this.localPlayerUniqueId != null && this.localPlayerUniqueId == packet.getEntityId()) {
            SetPlayerGameTypePacket localUpdate = new SetPlayerGameTypePacket();
            localUpdate.setGamemode(packet.getGameType().ordinal());
            this.player.getUpstream().sendPacket(localUpdate);
        }

        return PacketSignal.UNHANDLED;
    }

    @Override
    public PacketSignal handle(VoxelShapesPacket packet) {
        Map<String, Object> voxelShapes = new LinkedHashMap<>();
        voxelShapes.put("names", packet.getNameMap());
        voxelShapes.put("shapes", packet.getShapes());
        proxy.saveJson("voxel_shapes.json", voxelShapes);
        return PacketSignal.UNHANDLED;
    }

    @Override
    public PacketSignal handle(JigsawStructureDataPacket packet) {
        proxy.saveCompressedNBT("jigsaw_structure_data", packet.getJigsawStructureDataTag());
        return PacketSignal.UNHANDLED;
    }

    @Override
    public PacketSignal handle(SyncEntityPropertyPacket packet) {
        entityProperties.add(packet.getData());

        NbtMapBuilder root = NbtMap.builder();
        entityProperties.forEach(map -> root.put(map.getString("type"), map));
        proxy.saveCompressedNBT("entity_properties", root.build());
        return PacketSignal.UNHANDLED;
    }

    @Override
    public PacketSignal handle(ItemComponentPacket packet) {
        List<DataEntry> itemData = new ArrayList<>();
        NbtMapBuilder root = NbtMap.builder();
        for (ItemDefinition item : packet.getItems()) {
            root.putCompound(item.getIdentifier(), item.getComponentData());
            itemData.add(new DataEntry(item.getIdentifier(), item.getRuntimeId(), item.getVersion().ordinal(), item.isComponentBased()));
        }

        if (ProxyPass.CODEC.getProtocolVersion() >= 776) {
            for (DataEntry entry : itemData) {
                ProxyPass.legacyIdMap.put(entry.id(), entry.name());
            }

            DefinitionRegistry<ItemDefinition> itemDefinitions = ItemDefinitionRegistries.fromDefinitions(packet.getItems());
            this.session.getPeer().getCodecHelper().setItemDefinitions(itemDefinitions);
            player.getUpstream().getPeer().getCodecHelper().setItemDefinitions(itemDefinitions);

            itemData.sort(Comparator.comparing(o -> o.name));
            proxy.saveJson("runtime_item_states.json", itemData);
        }

        proxy.saveCompressedNBT("item_components", root.build());
        return PacketSignal.UNHANDLED;
    }

    @Override
    public PacketSignal handle(CraftingDataPacket packet) {
        RecipeUtils.writeRecipes(packet, this.proxy);
        return PacketSignal.UNHANDLED;
    }

    @Override
    public PacketSignal handle(TransferPacket packet) {
        String name = this.player.getIdentityData().displayName;
        InetSocketAddress proxyAddress = this.proxyAddress();
        if (packet.getAddress() == null || packet.getAddress().isBlank() || proxyAddress == null) {
            log.warn("Not following the transfer of {}: it names no server, or the client did not say how it joined", name);
            return PacketSignal.UNHANDLED;
        }

        Configuration.Address target = Configuration.Address.of(packet.getAddress(), packet.getPort());
        this.proxy.expectTransfer(this.player.getIdentityData(), target);
        log.info("{} is being transferred to {}, through the proxy", name, target.getAddress());

        TransferPacket rejoin = new TransferPacket();
        rejoin.setAddress(proxyAddress.getHostString());
        rejoin.setPort(proxyAddress.getPort());
        rejoin.setReloadWorld(packet.isReloadWorld());
        this.player.getUpstream().sendPacket(rejoin);
        return PacketSignal.HANDLED;
    }

    @Override
    public PacketSignal handle(DisconnectPacket packet) {
        this.player.disconnect(this.session, packet.getKickMessage(), packet.isMessageSkipped());
        return PacketSignal.HANDLED;
    }

    @Override
    public PacketSignal handle(CreativeContentPacket packet) {
        try {
            dumpCreativeItems(packet.getGroups(), packet.getContents());
        } catch (Exception e) {
            log.error("Failed to dump creative contents", e);
        }

        return PacketSignal.UNHANDLED;
    }

    private void dumpCreativeItems(List<CreativeItemGroup> groups, List<CreativeItemData> contents) {
        List<CreativeGroup> groupEntries = new ArrayList<>();
        for (CreativeItemGroup group : groups) {
            String categoryName = group.getCategory().name().toLowerCase();
            String name = group.getName();
            groupEntries.add(new CreativeGroup(name, categoryName, createItemEntry(group.getIcon())));
        }

        List<CreativeItemEntry> entries = new ArrayList<>();
        for (CreativeItemData content : contents) {
            entries.add(createCreativeItemEntry(content.getItem(), content.getGroupId()));
        }

        Map<String, Object> items = new HashMap<>();
        items.put("groups", groupEntries);
        items.put("items", entries);
        proxy.saveJson("creative_items.json", items);
    }

    private CreativeItemEntry createCreativeItemEntry(ItemData data, int groupId) {
        ItemEntry entry = createItemEntry(data);
        return new CreativeItemEntry(entry.getId(), entry.getDamage(), entry.getBlockRuntimeId(), entry.getBlockTag(), entry.getNbt(), groupId);
    }

    private ItemEntry createItemEntry(ItemData data) {
        ItemDefinition entry = data.getDefinition();
        String id = entry.getIdentifier();
        Integer damage = data.getDamage() == 0 ? null : (int) data.getDamage();

        String blockTag = null;
        Integer blockRuntimeId = null;
        if (data.getBlockDefinition() instanceof NbtBlockDefinitionRegistry.NbtBlockDefinition definition) {
            blockTag = encodeNbtToString(definition.tag());
        } else if (data.getBlockDefinition() != null) {
            blockRuntimeId = data.getBlockDefinition().getRuntimeId();
        }

        String tagData = data.getTag() == null ? null : encodeNbtToString(data.getTag());
        return new ItemEntry(id, damage, blockRuntimeId, blockTag, tagData);
    }

    @Nullable
    private InetSocketAddress proxyAddress() {
        String typed = this.player.getJoinAddress();
        if (typed == null || typed.isBlank()) {
            return null;
        }

        int port = this.proxy.getConfiguration().getProxy().getPort();
        String host = typed;
        int colon = typed.lastIndexOf(':');
        boolean bracketed = typed.startsWith("[");
        if (colon > 0 && (bracketed ? typed.charAt(colon - 1) == ']' : typed.indexOf(':') == colon)) {
            try {
                port = Integer.parseInt(typed.substring(colon + 1));
                host = typed.substring(0, colon);
            } catch (NumberFormatException e) {
                return null;
            }
        }

        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }

        return InetSocketAddress.createUnresolved(host, port);
    }

    private static Map<String, Integer> sortMap(Map<String, Integer> map) {
        return map.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        Map.Entry::getValue,
                        (oldValue, _) -> oldValue,
                        LinkedHashMap::new)
                );
    }

    private static String encodeNbtToString(NbtMap tag) {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream(); NBTOutputStream stream = new NBTOutputStream(new LittleEndianDataOutputStream(bytes))) {
            stream.writeTag(tag);
            return Base64.getEncoder().encodeToString(bytes.toByteArray());
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    @EqualsAndHashCode(callSuper = true)
    @Value
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonPropertyOrder({"id", "damage", "blockRuntimeId", "groupId", "block_state_b64", "nbt_b64"})
    private static class CreativeItemEntry extends ItemEntry {

        int groupId;

        public CreativeItemEntry(String id, Integer damage, Integer blockRuntimeId, String blockTag, String nbt, int groupId) {
            super(id, damage, blockRuntimeId, blockTag, nbt);
            this.groupId = groupId;
        }
    }

    @Data
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonPropertyOrder({"id", "damage", "blockRuntimeId", "block_state_b64", "nbt_b64"})
    private static class ItemEntry {

        private final String id;
        private final Integer damage;
        private final Integer blockRuntimeId;
        @JsonProperty("block_state_b64")
        private final String blockTag;
        @JsonProperty("nbt_b64")
        private final String nbt;
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonPropertyOrder({"name", "category", "icon"})
    private record CreativeGroup(String name, String category, ItemEntry icon) {
    }

    @JsonPropertyOrder({"name", "id", "version", "componentBased"})
    private record DataEntry(String name, int id, int version, boolean componentBased) {
    }
}
