package pl.tradeengine.adapter.outbound.hyperliquid;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Akcja Hyperliquid w msgpack — dokładnie tak, jak pakuje ją {@code msgpack.packb} w oficjalnym SDK, bo z tych
 * bajtów liczony jest hash, który podpisujemy. Inny bajt = inny hash = giełda odrzuca podpis (albo, gorzej,
 * przypisuje go innemu adresowi i odpowiada „brak konta”).
 *
 * <p>Własny koder, nie biblioteka: akcja to tylko nil, bool, liczba całkowita, napis, lista i mapa, a
 * {@code msgpack-core} na Javie 25 woła {@code sun.misc.Unsafe}, które kolejne wersje JDK usuwają — podpis zleceń
 * to ostatnie miejsce, które może przestać działać po aktualizacji Javy.
 *
 * <p>Dwie rzeczy, od których zależy zgodność: <b>kolejność kluczy mapy</b> (stąd tylko {@code LinkedHashMap} w
 * budowaniu akcji, nigdy {@code Map.of}) i <b>najmniejszy format</b> każdej wartości (dodatnie liczby jako uint,
 * napisy 32–255 B jako str8 — jak Python z {@code use_bin_type=True}). {@code HyperliquidSignerTest} przypina bajty
 * do wektorów z SDK, {@code HyperliquidMsgpackTest} granice formatów do specyfikacji.
 */
final class HyperliquidMsgpack {

    private HyperliquidMsgpack() {
    }

    static byte[] pack(Object value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, value);
        return out.toByteArray();
    }

    private static void write(ByteArrayOutputStream out, Object value) {
        switch (value) {
            case null -> out.write(0xc0);
            case Boolean flag -> out.write(flag ? 0xc3 : 0xc2);
            case Integer number -> writeLong(out, number);
            case Long number -> writeLong(out, number);
            case String text -> writeString(out, text);
            case Map<?, ?> map -> {
                header(out, map.size(), 0x80, 0xde, 0xdf);
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    write(out, entry.getKey());
                    write(out, entry.getValue());
                }
            }
            case List<?> list -> {
                header(out, list.size(), 0x90, 0xdc, 0xdd);
                for (Object item : list) {
                    write(out, item);
                }
            }
            // Liczby z przecinkiem idą do giełdy jako napisy ("1000.5") — double tutaj to błąd w budowaniu akcji.
            default -> throw new IllegalArgumentException("Nieobslugiwany typ w akcji: " + value.getClass());
        }
    }

    private static void writeLong(ByteArrayOutputStream out, long value) {
        if (value >= 0) {
            if (value < 0x80) {
                out.write((int) value);                                        // positive fixint
            } else if (value <= 0xffL) {
                out.write(0xcc);
                bigEndian(out, value, 1);
            } else if (value <= 0xffffL) {
                out.write(0xcd);
                bigEndian(out, value, 2);
            } else if (value <= 0xffffffffL) {
                out.write(0xce);
                bigEndian(out, value, 4);
            } else {
                out.write(0xcf);
                bigEndian(out, value, 8);
            }
        } else if (value >= -32) {
            out.write((int) (value & 0xff));                                   // negative fixint
        } else if (value >= Byte.MIN_VALUE) {
            out.write(0xd0);
            bigEndian(out, value, 1);
        } else if (value >= Short.MIN_VALUE) {
            out.write(0xd1);
            bigEndian(out, value, 2);
        } else if (value >= Integer.MIN_VALUE) {
            out.write(0xd2);
            bigEndian(out, value, 4);
        } else {
            out.write(0xd3);
            bigEndian(out, value, 8);
        }
    }

    private static void writeString(ByteArrayOutputStream out, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        int length = bytes.length;
        if (length < 32) {
            out.write(0xa0 | length);
        } else if (length <= 0xff) {
            out.write(0xd9);
            bigEndian(out, length, 1);
        } else if (length <= 0xffff) {
            out.write(0xda);
            bigEndian(out, length, 2);
        } else {
            out.write(0xdb);
            bigEndian(out, length, 4);
        }
        out.writeBytes(bytes);
    }

    /** Nagłówek mapy albo listy: do 15 elementów w jednym bajcie, potem 16 i 32 bity. */
    private static void header(ByteArrayOutputStream out, int size, int fix, int format16, int format32) {
        if (size < 16) {
            out.write(fix | size);
        } else if (size <= 0xffff) {
            out.write(format16);
            bigEndian(out, size, 2);
        } else {
            out.write(format32);
            bigEndian(out, size, 4);
        }
    }

    private static void bigEndian(ByteArrayOutputStream out, long value, int bytes) {
        for (int shift = (bytes - 1) * 8; shift >= 0; shift -= 8) {
            out.write((int) (value >>> shift) & 0xff);
        }
    }
}
