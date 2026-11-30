package shipwrights.genesis.space;

import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WritableBookContent;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/// Records of {@linkplain Observation observed} celestials, each a page of a book and quill:
/// `<celestial>genesis:moon#1a2b3c4d</celestial>`. That's text ZPS's data network can carry, and that a text display
/// shows as a portrait of the celestial, by way of the `celestial` text visualizer.
///
/// The hash after the id is there so a record can't just be written out by hand, rather than observed: one with the
/// wrong hash shows as plain text. It's no secret, as the client has to check it too, but working it out takes more
/// than copying an id.
public final class CelestialRecords {

    /// The name of the tag, and of the text visualizer that reads it
    public static final String TAG = "celestial";

    private static final String SALT = "genesis:celestial_record:";
    private static final int HASH_BYTES = 4;

    private CelestialRecords() {
    }

    /// What's inside the tag on a record of {@code id}: the id and its hash
    public static String contents(ResourceLocation id) {
        return id + "#" + hash(id);
    }

    /// A page recording {@code id}
    public static String page(ResourceLocation id) {
        return "<" + TAG + ">" + contents(id) + "</" + TAG + ">";
    }

    /// The celestial recorded by what's inside a tag, if its hash is right
    public static @Nullable ResourceLocation read(String contents) {
        int hashStart = contents.lastIndexOf('#');
        if (hashStart == -1) return null;
        ResourceLocation id = ResourceLocation.tryParse(contents.substring(0, hashStart).strip());
        if (id == null) return null;
        return contents.substring(hashStart + 1).strip().equalsIgnoreCase(hash(id)) ? id : null;
    }

    /// The celestial a whole page records, if it's a record and nothing else, with the right hash
    public static @Nullable ResourceLocation readPage(String page) {
        String open = "<" + TAG + ">";
        String close = "</" + TAG + ">";
        String stripped = page.strip();
        if (!stripped.startsWith(open) || !stripped.endsWith(close) || stripped.length() < open.length() + close.length()) {
            return null;
        }
        String contents = stripped.substring(open.length(), stripped.length() - close.length());
        return contents.contains("<") ? null : read(contents);
    }

    private static String hash(ResourceLocation id) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest((SALT + id).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, HASH_BYTES);
        } catch (NoSuchAlgorithmException e) {
            // Every Java platform has SHA-256
            throw new IllegalStateException(e);
        }
    }

    /// Whether {@code stack} is a book that a record can be added to: a book and quill with a page to spare
    public static boolean hasRoom(ItemStack stack) {
        return stack.is(Items.WRITABLE_BOOK) && pages(stack).size() < WritableBookContent.MAX_PAGES;
    }

    /// Adds a page recording {@code id} to the end of {@code book}, which must {@linkplain #hasRoom have room}
    public static void addTo(ItemStack book, ResourceLocation id) {
        List<Filterable<String>> pages = new ArrayList<>(pages(book));
        pages.add(Filterable.passThrough(page(id)));
        book.set(DataComponents.WRITABLE_BOOK_CONTENT,
                book.getOrDefault(DataComponents.WRITABLE_BOOK_CONTENT, WritableBookContent.EMPTY).withReplacedPages(pages));
    }

    private static List<Filterable<String>> pages(ItemStack book) {
        return book.getOrDefault(DataComponents.WRITABLE_BOOK_CONTENT, WritableBookContent.EMPTY).pages();
    }
}
