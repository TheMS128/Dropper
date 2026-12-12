package dropper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

class FileNamesTest {

    @ParameterizedTest(name = "[{index}] \"{0}\" -> \"{1}\"")
    @CsvSource(delimiter = '|', quoteCharacter = '\'', value = {
        "photo.jpg                     | photo.jpg",
        "Фото с отпуска.jpg            | Фото с отпуска.jpg",
        "../../Windows/evil.dll        | evil.dll",
        "..\\..\\Windows\\evil.dll     | evil.dll",
        "C:\\Users\\x\\a.txt           | a.txt",
        "evil.exe.                     | evil.exe",
        "'evil.exe . . '               | evil.exe",
        "CON                           | _CON",
        "con.txt                       | _con.txt",
        "Lpt9.log                      | _Lpt9.log",
        "CONSOLE.txt                   | CONSOLE.txt",
        "..                            | file",
        "'   '                         | file",
        "/                             | file",
    })
    void sanitize(String raw, String expected) {
        assertEquals(expected, FileNames.sanitize(raw));
    }

    @Test
    void nullBecomesFile() {
        assertEquals("file", FileNames.sanitize(null));
    }

    @Test
    void windowsForbiddenCharactersReplaced() {
        assertEquals("a_b_c_d_e_f_g_h.txt", FileNames.sanitize("a:b*c?d\"e<f>g|h.txt"));
    }

    @Test
    void controlCharactersReplaced() {
        assertEquals("a_b_c", FileNames.sanitize("a\u0000b\nc"));
    }

    @Test
    void rightToLeftOverrideRemoved() {
        // shown as "invoiceexe.pdf", but the real extension is .exe
        assertEquals("invoicefdp.exe", FileNames.sanitize("invoice\u202Efdp.exe"));
    }

    @Test
    void longNameKeepsExtension() {
        String s = FileNames.sanitize("x".repeat(500) + ".jpeg");
        assertEquals(FileNames.MAX_LENGTH, s.length());
        assertTrue(s.endsWith(".jpeg"));
    }

    @Test
    void longNameDoesNotSplitSurrogatePair() {
        String s = FileNames.sanitize("😀".repeat(300));
        assertFalse(Character.isHighSurrogate(s.charAt(s.length() - 1)));
    }

    @ParameterizedTest
    @CsvSource({"a.txt,0,a.txt", "a.txt,1,a (1).txt", "archive.tar.gz,2,archive.tar (2).gz", "README,3,README (3)", ".env,1,.env (1)"})
    void withIndex(String name, int index, String expected) {
        assertEquals(expected, FileNames.withIndex(name, index));
    }

    @Test
    void isPlain() {
        assertTrue(FileNames.isPlain("report.pdf"));
        assertFalse(FileNames.isPlain("../secret.txt"));
        assertFalse(FileNames.isPlain("sub\\file.txt"));
        assertFalse(FileNames.isPlain(""));
        assertFalse(FileNames.isPlain(null));
    }
}
