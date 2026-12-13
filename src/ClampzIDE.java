import diagnostics.ClampzError;
import interpreter.Interpreter;
import lexer.Lexer;
import lexer.Token;
import lexer.TokenType;
import parser.Grammar;
import parser.Parser;
import semantic.SemanticAnalyzer;
import semantic.Symbol;
import semantic.SymbolTable;

import javax.swing.*;
import javax.swing.border.AbstractBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.plaf.basic.BasicScrollBarUI;
import javax.swing.plaf.basic.BasicSplitPaneDivider;
import javax.swing.plaf.basic.BasicSplitPaneUI;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.text.*;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import javax.swing.undo.UndoManager;
import java.awt.*;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.event.*;
import java.awt.font.TextAttribute;
import java.awt.geom.Rectangle2D;
import java.awt.image.BaseMultiResolutionImage;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.prefs.Preferences;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Simple desktop editor for running the CLAMPZ lexer and parser on a program
public class ClampzIDE extends JFrame {

    // ---------- Themes ----------

    private record Theme(
        boolean dark,
        Color bg, Color surface, Color surfaceAlt, Color border,
        Color text, Color muted, Color accent, Color onAccent,
        Color ok, Color error, Color errorBg,
        Color selection, Color currentLine, Color hover, Color pressed,
        Color type, Color keyword, Color literal, Color string, Color comment
    ) { }

    // Light is warm paper and ink; dark is the same palette after sundown
    private static final Theme LIGHT = new Theme(false,
        hex(0xE8E4DA), hex(0xFBF9F4), hex(0xF2EFE7), hex(0xD4CEC0),
        hex(0x26231E), hex(0x7C7568), hex(0xB8432A), hex(0xFFF8F0),
        hex(0x3D7A36), hex(0xB3261E), hex(0xF5DCD4),
        hex(0xEEDDB6), hex(0xF4F0E6), hex(0xDDD8CB), hex(0xD1CBBC),
        hex(0x22577A), hex(0x8A2846), hex(0x9A5B13), hex(0x4A7A2C), hex(0x9C9486));

    private static final Theme DARK = new Theme(true,
        hex(0x151412), hex(0x1D1C19), hex(0x191816), hex(0x302E29),
        hex(0xE4DED2), hex(0x8D8678), hex(0xE07A52), hex(0x1A120E),
        hex(0x8DBF6A), hex(0xE8695A), hex(0x3A201B),
        hex(0x3F3829), hex(0x24221F), hex(0x2A2824), hex(0x35322C),
        hex(0x86B6D6), hex(0xD98AA6), hex(0xE0A85C), hex(0xA8C686), hex(0x6F695D));

    private static Color hex(int rgb) {
        return new Color(rgb);
    }

    private static Color mix(Color a, Color b, double t) {
        return new Color(
            (int) (a.getRed() + (b.getRed() - a.getRed()) * t),
            (int) (a.getGreen() + (b.getGreen() - a.getGreen()) * t),
            (int) (a.getBlue() + (b.getBlue() - a.getBlue()) * t));
    }

    private static final Preferences PREFS = Preferences.userRoot().node("clampz");

    private Theme theme = PREFS.getBoolean("darkMode", false) ? DARK : LIGHT;

    // ---------- Fonts and constants ----------

    private static final Font CODE_FONT = new Font(
        firstInstalled("JetBrains Mono", "Cascadia Code", "Consolas", Font.MONOSPACED), Font.PLAIN, 15);
    private static final Font UI_FONT = new Font(
        firstInstalled("Segoe UI", "Inter", Font.DIALOG), Font.PLAIN, 13);
    // Small spaced-out capitals for tabs and column headings
    private static final Font LABEL_FONT = UI_FONT.deriveFont(Font.BOLD, 11f)
        .deriveFont(Map.of(TextAttribute.TRACKING, 0.08f));

    private static String firstInstalled(String... families) {
        List<String> installed = Arrays.asList(
            GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames());
        for (String family : families) {
            if (installed.contains(family)) {
                return family;
            }
        }
        return families[families.length - 1];
    }

    // ---------- Logo ----------

    // The CLAMPZ logo with its white background made transparent and blank margins trimmed; null if missing
    private static final BufferedImage LOGO = loadLogo();

    private static BufferedImage loadLogo() {
        try {
            BufferedImage raw = null;
            java.net.URL url = ClampzIDE.class.getResource("/clampz-logo.png");
            if (url != null) {
                raw = ImageIO.read(url);
            } else {
                for (Path p : List.of(Path.of("src", "clampz-logo.png"), Path.of("clampz-logo.png"))) {
                    if (Files.exists(p)) {
                        raw = ImageIO.read(p.toFile());
                        break;
                    }
                }
            }
            return raw == null ? null : trim(knockOutWhite(raw));
        } catch (IOException e) {
            return null;
        }
    }

    // Turns white into transparency, keeping the soft anti-aliased edges of the red letters
    private static BufferedImage knockOutWhite(BufferedImage src) {
        BufferedImage out = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < src.getHeight(); y++) {
            for (int x = 0; x < src.getWidth(); x++) {
                int argb = src.getRGB(x, y);
                int r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF, b = argb & 0xFF;
                // How far the pixel is from white decides how opaque it stays
                int alpha = 255 - Math.min(r, Math.min(g, b));
                alpha = alpha * ((argb >>> 24) & 0xFF) / 255;
                if (alpha < 8) {
                    out.setRGB(x, y, 0);
                    continue;
                }
                double a = alpha / 255.0;
                int nr = clamp((int) Math.round((r - 255 * (1 - a)) / a));
                int ng = clamp((int) Math.round((g - 255 * (1 - a)) / a));
                int nb = clamp((int) Math.round((b - 255 * (1 - a)) / a));
                out.setRGB(x, y, (alpha << 24) | (nr << 16) | (ng << 8) | nb);
            }
        }
        return out;
    }

    private static int clamp(int v) {
        return Math.max(0, Math.min(255, v));
    }

    // Crops to the red lettering, ignoring stray specks in the corners
    private static BufferedImage trim(BufferedImage img) {
        int minX = img.getWidth(), minY = img.getHeight(), maxX = -1, maxY = -1;
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                int argb = img.getRGB(x, y);
                int r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF;
                if ((argb >>> 24) > 60 && r - g > 80) {
                    minX = Math.min(minX, x);
                    minY = Math.min(minY, y);
                    maxX = Math.max(maxX, x);
                    maxY = Math.max(maxY, y);
                }
            }
        }
        if (maxX < 0) {
            return img;
        }
        int pad = 4;
        minX = Math.max(0, minX - pad);
        minY = Math.max(0, minY - pad);
        maxX = Math.min(img.getWidth() - 1, maxX + pad);
        maxY = Math.min(img.getHeight() - 1, maxY + pad);
        return img.getSubimage(minX, minY, maxX - minX + 1, maxY - minY + 1);
    }

    // Smooth downscale in halving steps, which looks far better than one big jump
    private static BufferedImage scale(BufferedImage src, int width, int height) {
        BufferedImage current = src;
        int w = src.getWidth(), h = src.getHeight();
        do {
            w = Math.max(width, w / 2);
            h = Math.max(height, h / 2);
            BufferedImage next = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = next.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(current, 0, 0, w, h, null);
            g.dispose();
            current = next;
        } while (w != width || h != height);
        return current;
    }

    // Logo at a given on-screen height, with sharper copies for scaled (high-DPI) displays
    private static Image logoAtHeight(int height) {
        List<Image> variants = new ArrayList<>();
        for (double factor : new double[] {1, 1.25, 1.5, 2, 2.5, 3}) {
            int h = (int) Math.round(height * factor);
            int w = (int) Math.round((double) LOGO.getWidth() * h / LOGO.getHeight());
            variants.add(scale(LOGO, w, h));
        }
        return new BaseMultiResolutionImage(variants.toArray(new Image[0]));
    }

    // The wide logo centred on a square canvas, for the window and taskbar icon
    private static BufferedImage squareIcon(int size) {
        int w = size;
        int h = Math.max(1, (int) Math.round((double) LOGO.getHeight() * size / LOGO.getWidth()));
        BufferedImage icon = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = icon.createGraphics();
        g.drawImage(scale(LOGO, w, h), 0, (size - h) / 2, null);
        g.dispose();
        return icon;
    }

    private static final int MAX_OUTPUT_LINES = 5000;

    private static final String EXAMPLE =
        "// sum 1..5, skipping 3\n\n" +
        "int total = 0;\n\n" +
        "int main() {\n" +
        "    for (int i = 1; i <= 5; i++) {\n" +
        "        on (i == 3) {\n" +
        "            skip;\n" +
        "        }\n" +
        "        total = total + i;\n" +
        "        print(\"i = \" + i);\n" +
        "    }\n\n" +
        "    print(\"total = \" + total);\n" +
        "}\n";

    private enum OutKind { NORMAL, ERROR, WARNING, MUTED }

    private enum StatusKind { MUTED, BUSY, OK, ERROR }

    private record OutLine(String text, OutKind kind) { }

    // ---------- Components ----------

    private final JTextPane editor = new JTextPane() {
        // Disable line wrapping so long lines scroll horizontally
        @Override
        public boolean getScrollableTracksViewportWidth() {
            return getUI().getPreferredSize(this).width <= getParent().getSize().width;
        }

        // Paint the background ourselves so the caret's line can be highlighted
        @Override
        protected void paintComponent(Graphics g) {
            g.setColor(theme.surface());
            g.fillRect(0, 0, getWidth(), getHeight());
            try {
                Rectangle2D r = modelToView2D(getCaretPosition());
                if (r != null) {
                    g.setColor(theme.currentLine());
                    g.fillRect(0, (int) r.getY(), getWidth(), (int) r.getHeight());
                }
            } catch (BadLocationException ignored) {
                // Caret is always inside the document
            }
            super.paintComponent(g);
        }
    };
    private final LineGutter gutter = new LineGutter();
    private final JTextPane output = new JTextPane();
    private final List<OutLine> outputLines = new ArrayList<>();
    private final DefaultTableModel tokenModel =
        new DefaultTableModel(new Object[] {"Line", "Lexeme", "Token", "Category", "Remarks"}, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
    private final JTable tokenTable = new JTable(tokenModel);

    // Semantic analysis results: the final symbol table and every change to its values
    private final DefaultTableModel symbolModel = readOnlyModel(
        "No.", "Name", "Kind", "Type", "Scope", "Line", "Limit", "Used", "Value");
    private final JTable symbolTable = new JTable(symbolModel);
    private final DefaultTableModel changeModel = readOnlyModel("Line", "Symbol", "Before", "After", "Reason");
    private final JTable changeTable = new JTable(changeModel);
    private final FlatButton symbolsTab = new FlatButton("SYMBOLS", null, Kind.TAB);
    private final FlatButton changesTab = new FlatButton("CHANGES", null, Kind.TAB);
    // Text versions for the saved report; null until semantic analysis has run
    private String lastSymbolText;
    private String lastChangeText;

    private static DefaultTableModel readOnlyModel(String... columns) {
        return new DefaultTableModel(columns, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
    }
    private final DefaultTreeModel astModel = new DefaultTreeModel(new DefaultMutableTreeNode("Program"));
    private final JTree astTree = new JTree(astModel);
    private int astStatements;
    private final List<JScrollPane> scrollPanes = new ArrayList<>();

    private final CardLayout resultCards = new CardLayout();
    private final JPanel resultBody = themedPanel(resultCards, Theme::surface);
    private final FlatButton outputTab = new FlatButton("OUTPUT", null, Kind.TAB);
    private final FlatButton tokensTab = new FlatButton("TOKENS", null, Kind.TAB);
    private final FlatButton astTab = new FlatButton("AST", null, Kind.TAB);

    // Parse trace: every token the parser read from the symbol table and the rule that matched it
    private final DefaultTableModel traceModel =
        new DefaultTableModel(new Object[] {"Step", "Row", "Line", "Token", "Lexeme", "Matched by rule"}, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
    private final JTable traceTable = new JTable(traceModel);
    private final FlatButton traceTab = new FlatButton("TRACE", null, Kind.TAB);
    private List<Parser.TraceStep> lastTrace;

    private final JLabel fileLabel = themedLabel("", Theme::text);
    private final JLabel pathLabel = themedLabel("", Theme::muted);
    private final JLabel modeTag = new JLabel() {
        // Inverted block naming the editor's state, like a vim mode line
        @Override
        public Color getBackground() {
            return theme == null ? super.getBackground() : statusColor(theme);
        }

        @Override
        public Color getForeground() {
            return theme == null ? super.getForeground() : theme.surface();
        }
    };
    private final JLabel status = themedLabel(" ", Theme::text);
    private final JLabel caretLabel = themedLabel("Ln 1, Col 1", Theme::muted);
    private final FlatButton runButton = new FlatButton("Analyze", "F5", Kind.PRIMARY);
    private final FlatButton interpretButton = new FlatButton("Run", "F6", Kind.MENU);
    private final FlatButton stopButton = new FlatButton("Stop", null, Kind.MENU);
    private final FlatButton themeButton = new FlatButton("Dark", null, Kind.MENU);
    private final UndoManager undo = new UndoManager();

    private Path currentFile;
    // Tokens from the last analysis, kept for Save Tokens; null when the table is empty
    private List<Token> lastTokens;
    private DefaultMutableTreeNode lastAst;
    private String lastSourceName;
    private boolean dirty;
    private int errorLine = -1;
    private Object errorHighlight;
    private StatusKind statusKind = StatusKind.MUTED;
    private volatile boolean stopRequested;

    public static void launch() {
        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception ignored) {
                // Fall back to the default look and feel
            }
            new ClampzIDE().setVisible(true);
        });
    }

    public static void main(String[] args) {
        launch();
    }

    private ClampzIDE() {
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setSize(1040, 740);
        if (LOGO != null) {
            setIconImages(List.of(squareIcon(16), squareIcon(32), squareIcon(48), squareIcon(64)));
        }
        setMinimumSize(new Dimension(640, 420));
        setLocationRelativeTo(null);

        JPanel content = themedPanel(new BorderLayout(), Theme::bg);
        setContentPane(content);
        content.add(buildHeader(), BorderLayout.NORTH);
        content.add(buildCenter(), BorderLayout.CENTER);
        content.add(buildStatusBar(), BorderLayout.SOUTH);

        setupEditor();
        setupShortcuts();
        setupFileDrop();

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (confirmDiscard()) {
                    dispose();
                    System.exit(0);
                }
            }
        });

        applyTheme();

        Path sample = Path.of("programs", "test.clampz");
        if (Files.exists(sample)) {
            openFile(sample);
        } else {
            setEditorText(EXAMPLE);
            currentFile = null;
            setDirty(false);
        }
        clearTokens();
        setStatus("F5 runs the lexer and parser; F6 also runs the interpreter.", StatusKind.MUTED);
    }

    // ---------- Layout ----------

    private JComponent buildHeader() {
        JPanel header = themedPanel(new BorderLayout(), Theme::bg);
        header.setBorder(BorderFactory.createCompoundBorder(
            new SideBorder(false, true), BorderFactory.createEmptyBorder(6, 12, 6, 8)));

        JPanel left = row(Theme::bg);
        JLabel brand = themedLabel("clampz", Theme::accent);
        brand.setFont(CODE_FONT.deriveFont(Font.BOLD, 15f));
        if (LOGO != null) {
            brand.setText(null);
            brand.setIcon(new ImageIcon(logoAtHeight(34)));
            brand.setToolTipText("CLAMPZ");
        }
        left.add(brand);
        left.add(Box.createHorizontalStrut(10));
        left.add(new VerticalRule());
        left.add(Box.createHorizontalStrut(4));
        left.add(menu("New", "Start a new program (Ctrl+N)", this::newFile));
        left.add(menu("Open", "Open a .clampz or .clz file (Ctrl+O), or drop one onto the window", this::chooseAndOpen));
        left.add(menu("Save", "Save (Ctrl+S)", () -> save(false)));
        left.add(menu("Example", "Load a short example program", () -> {
            if (confirmDiscard()) {
                setEditorText(EXAMPLE);
                currentFile = null;
                setDirty(false);
            }
        }));

        JPanel right = row(Theme::bg);
        themeButton.setToolTipText("Switch theme (Ctrl+Shift+D)");
        themeButton.addActionListener(e -> toggleTheme());
        right.add(themeButton);
        stopButton.setToolTipText("Stop the analysis");
        stopButton.setEnabled(false);
        stopButton.addActionListener(e -> stopRequested = true);
        right.add(stopButton);
        interpretButton.setToolTipText("Parse, then run the program with the interpreter (F6)");
        interpretButton.addActionListener(e -> run(true));
        right.add(interpretButton);
        right.add(Box.createHorizontalStrut(8));
        runButton.setToolTipText("Run the lexer and parser (Ctrl+Enter or F5)");
        runButton.addActionListener(e -> run(false));
        right.add(runButton);

        header.add(left, BorderLayout.WEST);
        header.add(right, BorderLayout.EAST);
        return header;
    }

    private JComponent buildCenter() {
        editor.setFont(CODE_FONT);
        editor.setOpaque(false);
        editor.setMargin(new Insets(6, 12, 6, 12));
        editor.putClientProperty("caretWidth", 2);
        JScrollPane editorScroll = scroll(editor, Theme::surface);
        editorScroll.setRowHeaderView(gutter);

        // Strip above the editor naming the open file and its folder
        JPanel fileStrip = row(Theme::surfaceAlt);
        fileStrip.setBorder(BorderFactory.createCompoundBorder(
            new SideBorder(false, true), BorderFactory.createEmptyBorder(5, 14, 5, 14)));
        fileLabel.setFont(CODE_FONT.deriveFont(Font.BOLD, 12f));
        pathLabel.setFont(CODE_FONT.deriveFont(12f));
        fileStrip.add(fileLabel);
        fileStrip.add(Box.createHorizontalStrut(10));
        fileStrip.add(pathLabel);

        JPanel editorPane = themedPanel(new BorderLayout(), Theme::surface);
        editorPane.add(fileStrip, BorderLayout.NORTH);
        editorPane.add(editorScroll, BorderLayout.CENTER);

        output.setEditable(false);
        output.setFont(CODE_FONT.deriveFont(13f));
        output.setMargin(new Insets(8, 14, 8, 14));

        // Tokens: Line | Lexeme | Token | Category | Remarks; invalid tokens in the error colour
        setUpTable(tokenTable, 0, new CellRenderer(col -> switch (col) {
            case 0 -> theme.muted();
            case 2 -> theme.keyword();
            case 3, 4 -> theme.comment();
            default -> theme.text();
        }, 0) {
            @Override
            public Component getTableCellRendererComponent(
                    JTable table, Object value, boolean selected, boolean focused, int row, int col) {
                super.getTableCellRendererComponent(table, value, selected, focused, row, col);
                if (col > 0 && tokenModel.getValueAt(row, 2) == TokenType.INVALID) {
                    setForeground(theme.error());
                }
                return this;
            }
        });
        int[] tokenWidths = {56, 200, 160, 170, 320};
        for (int i = 0; i < tokenWidths.length; i++) {
            tokenTable.getColumnModel().getColumn(i).setPreferredWidth(tokenWidths[i]);
        }
        tokenTable.getColumnModel().getColumn(0).setMaxWidth(64);

        // Symbols: No. | Name | Kind | Type | Scope | Line | Limit | Used | Value
        setUpTable(symbolTable, 5, new CellRenderer(col -> switch (col) {
            case 0, 4, 5, 7 -> theme.muted();
            case 2 -> theme.keyword();
            case 3 -> theme.type();
            case 6, 8 -> theme.literal();
            default -> theme.text();
        }, 0, 5));
        int[] symbolWidths = {44, 120, 80, 70, 140, 48, 80, 48, 260};
        for (int i = 0; i < symbolWidths.length; i++) {
            symbolTable.getColumnModel().getColumn(i).setPreferredWidth(symbolWidths[i]);
        }
        symbolTable.getColumnModel().getColumn(0).setMaxWidth(56);
        symbolTable.getColumnModel().getColumn(5).setMaxWidth(60);

        // Changes: Line | Symbol | Before | After | Reason
        setUpTable(changeTable, 0, new CellRenderer(col -> switch (col) {
            case 0, 2, 4 -> theme.muted();
            case 3 -> theme.literal();
            default -> theme.text();
        }, 0));
        int[] changeWidths = {56, 130, 150, 150, 380};
        for (int i = 0; i < changeWidths.length; i++) {
            changeTable.getColumnModel().getColumn(i).setPreferredWidth(changeWidths[i]);
        }
        changeTable.getColumnModel().getColumn(0).setMaxWidth(64);
        // Trace: Step | Row | Line | Token | Lexeme | Matched by rule (indented by recursion depth)
        setUpTable(traceTable, 2, new CellRenderer(col -> switch (col) {
            case 0, 1, 2 -> theme.muted();
            case 3 -> theme.keyword();
            case 5 -> theme.type();
            default -> theme.text();
        }, 0, 1, 2) {
            @Override
            public Component getTableCellRendererComponent(
                    JTable table, Object value, boolean selected, boolean focused, int row, int col) {
                super.getTableCellRendererComponent(table, value, selected, focused, row, col);
                if (col == 5 && String.valueOf(value).contains("error recovery")) {
                    setForeground(theme.error());
                }
                return this;
            }
        });
        int[] traceWidths = {56, 56, 56, 170, 170, 420};
        for (int i = 0; i < traceWidths.length; i++) {
            traceTable.getColumnModel().getColumn(i).setPreferredWidth(traceWidths[i]);
        }
        for (int i = 0; i < 3; i++) {
            traceTable.getColumnModel().getColumn(i).setMaxWidth(70);
        }

        astTree.setFont(CODE_FONT.deriveFont(13f));
        astTree.setRowHeight(22);
        astTree.setRootVisible(true);
        astTree.setShowsRootHandles(true);
        astTree.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        astTree.setCellRenderer(new AstRenderer());
        astTree.addMouseListener(new MouseAdapter() {
            // Double-click a node to jump to the line it came from
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() != 2) {
                    return;
                }
                TreePath path = astTree.getPathForLocation(e.getX(), e.getY());
                if (path != null && path.getLastPathComponent() instanceof DefaultMutableTreeNode node
                        && node.getUserObject() instanceof AstLabel label && label.line() > 0) {
                    goToLine(label.line());
                }
            }
        });

        resultBody.add(scroll(output, Theme::surface), "Output");
        resultBody.add(scroll(tokenTable, Theme::surface), "Tokens");
        resultBody.add(scroll(astTree, Theme::surface), "AST");
        resultBody.add(scroll(symbolTable, Theme::surface), "Symbols");
        resultBody.add(scroll(changeTable, Theme::surface), "Changes");
        outputTab.addActionListener(e -> showResultTab("Output"));
        tokensTab.addActionListener(e -> showResultTab("Tokens"));
        astTab.addActionListener(e -> showResultTab("AST"));
        symbolsTab.addActionListener(e -> showResultTab("Symbols"));
        changesTab.addActionListener(e -> showResultTab("Changes"));
        resultBody.add(scroll(traceTable, Theme::surface), "Trace");
        traceTab.addActionListener(e -> showResultTab("Trace"));
        traceTab.setToolTipText("Each token the parser read from the symbol table, and the grammar rule that matched it");
        showResultTab("Output");

        JPanel resultHeader = themedPanel(new BorderLayout(), Theme::surfaceAlt);
        resultHeader.setBorder(BorderFactory.createCompoundBorder(
            new SideBorder(true, true), BorderFactory.createEmptyBorder(0, 14, 0, 6)));
        JPanel tabs = row(Theme::surfaceAlt);
        tabs.add(outputTab);
        tabs.add(Box.createHorizontalStrut(18));
        tabs.add(tokensTab);
        tabs.add(Box.createHorizontalStrut(18));
        tabs.add(astTab);
        tabs.add(Box.createHorizontalStrut(18));
        tabs.add(traceTab);
        tabs.add(Box.createHorizontalStrut(18));
        tabs.add(symbolsTab);
        tabs.add(Box.createHorizontalStrut(18));
        tabs.add(changesTab);
        resultHeader.add(tabs, BorderLayout.WEST);
        JPanel resultActions = row(Theme::surfaceAlt);
        resultActions.add(menu("Expand", "Expand every node of the AST", () -> setAstExpanded(true)));
        resultActions.add(menu("Collapse", "Collapse the AST to its statements", () -> setAstExpanded(false)));
        resultActions.add(menu("Grammar", "Show the grammar, its transition diagrams and the LL(1) parsing table",
            this::showGrammar));
        resultActions.add(menu("Rules", "Show the semantic rule for each syntactic rule", this::showRules));
        resultActions.add(menu("Save report", "Save the tokens, AST and symbol table to a .txt file (Ctrl+Shift+T)",
            this::saveTokens));
        resultActions.add(menu("Clear", "Clear the output panel", this::clearOutput));
        resultHeader.add(resultActions, BorderLayout.EAST);

        JPanel results = themedPanel(new BorderLayout(), Theme::surface);
        results.add(resultHeader, BorderLayout.NORTH);
        results.add(resultBody, BorderLayout.CENTER);

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, editorPane, results);
        split.setUI(new BasicSplitPaneUI() {
            @Override
            public BasicSplitPaneDivider createDefaultDivider() {
                BasicSplitPaneDivider divider = new BasicSplitPaneDivider(this) {
                    @Override
                    public void paint(Graphics g) {
                        g.setColor(theme.bg());
                        g.fillRect(0, 0, getWidth(), getHeight());
                        g.setColor(theme.border());
                        g.fillRect(0, 0, getWidth(), 1);
                    }
                };
                divider.setBorder(null);
                return divider;
            }
        });
        split.setDividerSize(6);
        split.setResizeWeight(0.65);
        split.setDividerLocation(440);
        split.setBorder(null);
        split.setContinuousLayout(true);
        return split;
    }

    private JComponent buildStatusBar() {
        JPanel bar = themedPanel(new BorderLayout(10, 0), Theme::bg);
        bar.setBorder(new SideBorder(true, false));
        Font small = CODE_FONT.deriveFont(12f);
        modeTag.setOpaque(true);
        modeTag.setFont(CODE_FONT.deriveFont(Font.BOLD, 11f));
        modeTag.setHorizontalAlignment(SwingConstants.CENTER);
        modeTag.setBorder(BorderFactory.createEmptyBorder(4, 10, 4, 10));
        // Fixed width so the message doesn't shift as the tag changes
        modeTag.setPreferredSize(new Dimension(
            modeTag.getFontMetrics(modeTag.getFont()).stringWidth("PARSING") + 22, 22));
        status.setFont(small);
        caretLabel.setFont(small);
        caretLabel.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 14));
        bar.add(modeTag, BorderLayout.WEST);
        bar.add(status, BorderLayout.CENTER);
        bar.add(caretLabel, BorderLayout.EAST);
        return bar;
    }

    private void updateTokenTab() {
        int count = tokenModel.getRowCount();
        tokensTab.setText(count == 0 ? "TOKENS" : "TOKENS  " + count);
        tokensTab.revalidate();
        tokensTab.repaint();
    }

    private void updateAstTab() {
        astTab.setText(astStatements == 0 ? "AST" : "AST  " + astStatements);
        astTab.revalidate();
        astTab.repaint();
    }

    private void updateSemanticTabs() {
        int symbols = symbolModel.getRowCount();
        int changes = changeModel.getRowCount();
        symbolsTab.setText(symbols == 0 ? "SYMBOLS" : "SYMBOLS  " + symbols);
        changesTab.setText(changes == 0 ? "CHANGES" : "CHANGES  " + changes);
        for (FlatButton tab : List.of(symbolsTab, changesTab)) {
            tab.revalidate();
            tab.repaint();
        }
    }

    private void updateTraceTab() {
        int count = traceModel.getRowCount();
        traceTab.setText(count == 0 ? "TRACE" : "TRACE  " + count);
        traceTab.revalidate();
        traceTab.repaint();
    }

    private void showResultTab(String name) {
        resultCards.show(resultBody, name);
        outputTab.selected = name.equals("Output");
        tokensTab.selected = name.equals("Tokens");
        astTab.selected = name.equals("AST");
        symbolsTab.selected = name.equals("Symbols");
        changesTab.selected = name.equals("Changes");
        traceTab.selected = name.equals("Trace");
        for (FlatButton tab : List.of(outputTab, tokensTab, astTab, traceTab, symbolsTab, changesTab)) {
            tab.repaint();
        }
    }

    // Shared look and behaviour of the result tables; double-clicking a row jumps to its line
    private void setUpTable(JTable table, int lineColumn, CellRenderer renderer) {
        table.setFont(CODE_FONT.deriveFont(13f));
        table.setRowHeight(22);
        table.setShowGrid(false);
        table.setIntercellSpacing(new Dimension(0, 0));
        table.setFillsViewportHeight(true);
        table.getTableHeader().setReorderingAllowed(false);
        table.getTableHeader().setDefaultRenderer(new HeaderRenderer());
        table.setDefaultRenderer(Object.class, renderer);
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                int row = table.getSelectedRow();
                if (e.getClickCount() == 2 && row >= 0
                        && table.getModel().getValueAt(row, lineColumn) instanceof Integer line) {
                    goToLine(line);
                }
            }
        });
    }

    // The semantic rule applied to each syntactic rule (evidence for "a rule for every syntactic rule")
    private void showRules() {
        DefaultTableModel model = readOnlyModel("Rule", "Syntax", "Semantic rule");
        for (SemanticAnalyzer.Rule rule : SemanticAnalyzer.RULES) {
            model.addRow(new Object[] {rule.id(), rule.syntax(), rule.rule()});
        }
        JTable table = new JTable(model);
        setUpTable(table, 0, new CellRenderer(col -> switch (col) {
            case 0 -> theme.muted();
            case 1 -> theme.keyword();
            default -> theme.text();
        }));
        table.getColumnModel().getColumn(0).setMaxWidth(50);
        table.getColumnModel().getColumn(1).setPreferredWidth(330);
        table.getColumnModel().getColumn(2).setPreferredWidth(720);
        table.setBackground(theme.surface());
        table.getTableHeader().setBackground(theme.surfaceAlt());
        JScrollPane pane = new JScrollPane(table);
        pane.setPreferredSize(new Dimension(1100, 560));
        pane.getViewport().setBackground(theme.surface());
        JOptionPane.showMessageDialog(this, pane, "CLAMPZ semantic rules", JOptionPane.PLAIN_MESSAGE);
    }

    // ---------- Grammar window: productions, FIRST/FOLLOW, transition diagrams, parsing table ----------

    private JDialog grammarWindow;

    private void showGrammar() {
        if (grammarWindow != null) {
            grammarWindow.setVisible(true);
            grammarWindow.toFront();
            return;
        }

        JDialog dialog = new JDialog(this, "CLAMPZ grammar  \\u00b7  " + Grammar.RULES.size() + " nonterminals  \\u00b7  "
            + Grammar.PRODUCTIONS.size() + " productions  \\u00b7  " + (Grammar.TERMINALS.size() - 1) + " terminals",
            false);
        CardLayout cards = new CardLayout();
        JPanel body = themedPanel(cards, Theme::surface);

        // Productions, numbered as the parsing table refers to them
        JTable productions = grammarTable(new String[] {"No.", "Nonterminal", "", "Production", "Parsed by"});
        DefaultTableModel productionModel = (DefaultTableModel) productions.getModel();
        for (Grammar.Rule rule : Grammar.RULES) {
            for (int i = 0; i < rule.productions().size(); i++) {
                Grammar.Production p = rule.productions().get(i);
                productionModel.addRow(new Object[] {"P" + p.number(), i == 0 ? "<" + rule.name() + ">" : "",
                    i == 0 ? "\\u2192" : "|", p.bodyText(), i == 0 ? rule.method() + "()" : ""});
            }
        }
        setUpTable(productions, 0, new CellRenderer(col -> switch (col) {
            case 0, 2, 4 -> theme.muted();
            case 1 -> theme.type();
            default -> theme.text();
        }, 0));
        int[] productionWidths = {60, 200, 30, 560, 180};
        for (int i = 0; i < productionWidths.length; i++) {
            productions.getColumnModel().getColumn(i).setPreferredWidth(productionWidths[i]);
        }
        productions.getColumnModel().getColumn(0).setMaxWidth(70);
        productions.getColumnModel().getColumn(2).setMaxWidth(36);

        // FIRST and FOLLOW sets, which the parsing table is built from
        JTable sets = grammarTable(new String[] {"Nonterminal", "FIRST", "FOLLOW"});
        DefaultTableModel setModel = (DefaultTableModel) sets.getModel();
        for (Grammar.Rule rule : Grammar.RULES) {
            setModel.addRow(new Object[] {"<" + rule.name() + ">",
                "{ " + String.join(", ", Grammar.FIRST.get(rule.name())) + " }",
                "{ " + String.join(", ", Grammar.FOLLOW.get(rule.name())) + " }"});
        }
        setUpTable(sets, 0, new CellRenderer(col -> col == 0 ? theme.type() : theme.text()));
        sets.getColumnModel().getColumn(0).setPreferredWidth(200);
        sets.getColumnModel().getColumn(1).setPreferredWidth(480);
        sets.getColumnModel().getColumn(2).setPreferredWidth(480);

        // Transition diagrams: pick a nonterminal on the left
        DiagramPanel diagram = new DiagramPanel();
        DefaultListModel<String> names = new DefaultListModel<>();
        Grammar.RULES.forEach(rule -> names.addElement(rule.name()));
        JList<String> list = new JList<>(names) {
            @Override
            public Color getBackground() {
                return theme == null ? super.getBackground() : theme.surfaceAlt();
            }
        };
        list.setFont(CODE_FONT.deriveFont(13f));
        list.setFixedCellHeight(24);
        list.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> l, Object value, int index,
                    boolean selected, boolean focused) {
                super.getListCellRendererComponent(l, "<" + value + ">", index, selected, false);
                setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 12));
                setBackground(selected ? theme.selection() : theme.surfaceAlt());
                setForeground(theme.type());
                return this;
            }
        });
        list.addListSelectionListener(e -> diagram.show(list.getSelectedValue()));
        list.setSelectedIndex(Grammar.RULES.indexOf(Grammar.rule("statement")));
        JPanel diagrams = themedPanel(new BorderLayout(), Theme::surface);
        JScrollPane listScroll = scroll(list, Theme::surfaceAlt);
        listScroll.setPreferredSize(new Dimension(230, 100));
        diagrams.add(listScroll, BorderLayout.WEST);
        diagrams.add(scroll(diagram, Theme::surface), BorderLayout.CENTER);
        diagrams.add(grammarNote("Each production is one path from the start state 0 to the final state (double circle). "
            + "An edge with a token is matched against the next token; an edge with a <rule> calls that rule's method."),
            BorderLayout.SOUTH);

        // LL(1) parsing table: M[nonterminal, next token] = production to use
        String[] columns = Grammar.TERMINALS.toArray(new String[0]);
        JTable table = grammarTable(columns);
        DefaultTableModel tableModel = (DefaultTableModel) table.getModel();
        for (Grammar.Rule rule : Grammar.RULES) {
            Object[] cells = new Object[columns.length];
            for (int c = 0; c < columns.length; c++) {
                Integer number = Grammar.TABLE.get(rule.name()).get(columns[c]);
                cells[c] = number == null ? "" : "P" + number;
            }
            tableModel.addRow(cells);
        }
        setUpTable(table, 0, new CellRenderer(col -> theme.text()) {
            @Override
            public Component getTableCellRendererComponent(
                    JTable t, Object value, boolean selected, boolean focused, int row, int col) {
                super.getTableCellRendererComponent(t, value, selected, focused, row, col);
                setHorizontalAlignment(CENTER);
                String nonterminal = Grammar.RULES.get(row).name();
                String terminal = columns[col];
                Integer number = Grammar.TABLE.get(nonterminal).get(terminal);
                boolean conflict = Grammar.CONFLICTS.stream()
                    .anyMatch(c -> c.nonterminal().equals(nonterminal) && c.terminal().equals(terminal));
                setForeground(conflict ? theme.accent() : theme.text());
                setToolTipText(number == null ? "M[<" + nonterminal + ">, " + terminal + "] is empty: a syntax error"
                    : "M[<" + nonterminal + ">, " + terminal + "] = P" + number + ":  "
                        + Grammar.production(number) + (conflict ? "   (conflict resolved: see below)" : ""));
                return this;
            }
        });
        table.getTableHeader().setDefaultRenderer(new HeaderRenderer() {
            @Override
            public Component getTableCellRendererComponent(
                    JTable t, Object value, boolean selected, boolean focused, int row, int col) {
                super.getTableCellRendererComponent(t, value, selected, focused, row, col);
                setText(String.valueOf(value));
                setHorizontalAlignment(CENTER);
                setForeground(theme.keyword());
                return this;
            }
        });
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        for (int c = 0; c < columns.length; c++) {
            int width = table.getFontMetrics(table.getFont()).stringWidth(columns[c]) + 34;
            table.getColumnModel().getColumn(c).setPreferredWidth(Math.max(58, width));
        }
        // Nonterminal names stay in view while the table scrolls sideways
        JTable rowNames = grammarTable(new String[] {"Nonterminal"});
        Grammar.RULES.forEach(rule -> ((DefaultTableModel) rowNames.getModel()).addRow(new Object[] {"<" + rule.name() + ">"}));
        setUpTable(rowNames, 0, new CellRenderer(col -> theme.type()));
        rowNames.setPreferredScrollableViewportSize(new Dimension(210, 100));
        JScrollPane tableScroll = scroll(table, Theme::surface);
        tableScroll.setRowHeaderView(rowNames);
        tableScroll.setCorner(ScrollPaneConstants.UPPER_LEFT_CORNER, rowNames.getTableHeader());
        StringBuilder note = new StringBuilder("Rows: nonterminals. Columns: the next token ($ = end of file). "
            + "An empty cell means a syntax error. Hover a cell to see its production.");
        for (Grammar.Conflict c : Grammar.CONFLICTS) {
            note.append("  Conflict at M[<").append(c.nonterminal()).append(">, ").append(c.terminal()).append("]: ")
                .append(c.reason());
        }
        JPanel tableView = themedPanel(new BorderLayout(), Theme::surface);
        tableView.add(tableScroll, BorderLayout.CENTER);
        tableView.add(grammarNote(note.toString()), BorderLayout.SOUTH);

        body.add(scroll(productions, Theme::surface), "Productions");
        body.add(scroll(sets, Theme::surface), "First");
        body.add(diagrams, "Diagrams");
        body.add(tableView, "Table");

        // Tabs along the top, in the same style as the result panel
        String[][] views = {
            {"Productions", "PRODUCTIONS"}, {"First", "FIRST & FOLLOW"},
            {"Diagrams", "TRANSITION DIAGRAMS"}, {"Table", "PARSING TABLE"}};
        List<FlatButton> tabButtons = new ArrayList<>();
        JPanel tabs = row(Theme::surfaceAlt);
        tabs.setBorder(BorderFactory.createCompoundBorder(
            new SideBorder(false, true), BorderFactory.createEmptyBorder(0, 14, 0, 14)));
        for (String[] view : views) {
            FlatButton tab = new FlatButton(view[1], null, Kind.TAB);
            tab.addActionListener(e -> {
                cards.show(body, view[0]);
                tabButtons.forEach(b -> {
                    b.selected = b == tab;
                    b.repaint();
                });
            });
            tabButtons.add(tab);
            if (tabs.getComponentCount() > 0) {
                tabs.add(Box.createHorizontalStrut(18));
            }
            tabs.add(tab);
        }
        tabButtons.get(0).selected = true;

        JPanel content = themedPanel(new BorderLayout(), Theme::surface);
        content.add(tabs, BorderLayout.NORTH);
        content.add(body, BorderLayout.CENTER);
        dialog.setContentPane(content);
        dialog.setSize(1180, 720);
        dialog.setLocationRelativeTo(this);
        grammarWindow = dialog;
        dialog.setVisible(true);
    }

    // A read-only table for the grammar window, coloured by the current theme
    private JTable grammarTable(String[] columns) {
        JTable table = new JTable(new DefaultTableModel(columns, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        }) {
            @Override
            public Color getBackground() {
                return theme == null ? super.getBackground() : theme.surface();
            }
        };
        table.getTableHeader().setBackground(theme.surface());
        return table;
    }

    private JComponent grammarNote(String text) {
        JTextArea note = new JTextArea(text) {
            @Override
            public Color getBackground() {
                return theme == null ? super.getBackground() : theme.surfaceAlt();
            }

            @Override
            public Color getForeground() {
                return theme == null ? super.getForeground() : theme.muted();
            }
        };
        note.setEditable(false);
        note.setLineWrap(true);
        note.setWrapStyleWord(true);
        note.setFont(UI_FONT.deriveFont(12.5f));
        note.setBorder(BorderFactory.createCompoundBorder(
            new SideBorder(true, false), BorderFactory.createEmptyBorder(8, 14, 8, 14)));
        return note;
    }

    // Draws the transition diagram of one nonterminal: states as circles, one row (path) per production
    private class DiagramPanel extends JPanel {
        private static final int R = 15;
        private static final int LANE = 58;
        private static final int TOP = 92;
        private static final int LEFT = 90;

        private Grammar.Diagram diagram;
        private String method = "";

        void show(String nonterminal) {
            if (nonterminal == null) {
                return;
            }
            diagram = Grammar.diagram(nonterminal);
            method = Grammar.rule(nonterminal).method();
            revalidate();
            repaint();
        }

        @Override
        public Color getBackground() {
            return theme == null ? super.getBackground() : theme.surface();
        }

        private Font labelFont() {
            return CODE_FONT.deriveFont(13f);
        }

        // Width of one edge: room for the longest label on this diagram
        private int column() {
            FontMetrics fm = getFontMetrics(labelFont());
            int widest = 0;
            for (List<Grammar.Edge> path : diagram.paths()) {
                for (Grammar.Edge edge : path) {
                    widest = Math.max(widest, fm.stringWidth(edge.label()));
                }
            }
            return Math.max(96, widest + 56);
        }

        private int longestPath() {
            return diagram.paths().stream().mapToInt(List::size).max().orElse(1);
        }

        @Override
        public Dimension getPreferredSize() {
            if (diagram == null) {
                return new Dimension(400, 300);
            }
            return new Dimension(LEFT + longestPath() * column() + R + 80,
                TOP + diagram.paths().size() * LANE + 20);
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            if (diagram == null) {
                return;
            }
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            List<List<Grammar.Edge>> paths = diagram.paths();
            int col = column();
            int bend = (int) (col * 0.32);
            int x0 = LEFT;
            int xF = LEFT + longestPath() * col;
            int yMid = TOP + (paths.size() - 1) * LANE / 2;

            g2.setColor(theme.type());
            g2.setFont(CODE_FONT.deriveFont(Font.BOLD, 17f));
            g2.drawString("<" + diagram.nonterminal() + ">", 24, 34);
            g2.setColor(theme.muted());
            g2.setFont(UI_FONT.deriveFont(12.5f));
            g2.drawString("parsed by " + method + "()   \\u00b7   " + paths.size()
                + (paths.size() == 1 ? " production" : " productions") + "   \\u00b7   states 0 to "
                + diagram.finalState(), 24, 56);

            // Arrow into the start state
            g2.setStroke(new BasicStroke(1.4f));
            g2.setColor(theme.muted());
            drawArrow(g2, new int[] {x0 - R - 42, x0 - R}, new int[] {yMid, yMid});
            g2.setFont(UI_FONT.deriveFont(11f));
            g2.drawString("start", x0 - R - 44, yMid - 8);

            FontMetrics fm = g2.getFontMetrics(labelFont());
            for (int lane = 0; lane < paths.size(); lane++) {
                int y = TOP + lane * LANE;
                List<Grammar.Edge> path = paths.get(lane);
                for (int j = 0; j < path.size(); j++) {
                    Grammar.Edge edge = path.get(j);
                    boolean fromStart = j == 0;
                    boolean toFinal = j == path.size() - 1;
                    int fromX = x0 + j * col;
                    int toX = x0 + (j + 1) * col;
                    int[] p1 = fromStart ? new int[] {x0 + bend, y} : new int[] {fromX + R, y};
                    int[] p2 = toFinal ? new int[] {xF - bend, y} : new int[] {toX - R, y};
                    List<int[]> points = new ArrayList<>();
                    if (fromStart) {
                        points.add(onCircle(x0, yMid, p1[0], p1[1]));
                    }
                    points.add(p1);
                    points.add(p2);
                    if (toFinal) {
                        points.add(onCircle(xF, yMid, p2[0], p2[1]));
                    }
                    g2.setColor(theme.muted());
                    drawArrow(g2, points.stream().mapToInt(p -> p[0]).toArray(),
                        points.stream().mapToInt(p -> p[1]).toArray());

                    String label = edge.label();
                    boolean nonterminal = Grammar.isNonterminal(label);
                    g2.setFont(nonterminal ? labelFont() : labelFont().deriveFont(Font.BOLD));
                    g2.setColor(label.equals(Grammar.EPSILON) ? theme.muted()
                        : nonterminal ? theme.type() : theme.keyword());
                    int labelX = (p1[0] + p2[0]) / 2 - fm.stringWidth(label) / 2;
                    g2.drawString(label, labelX, y - 7);

                    if (!toFinal) {
                        drawState(g2, toX, y, edge.to(), false);
                    }
                }
            }
            drawState(g2, x0, yMid, 0, false);
            drawState(g2, xF, yMid, diagram.finalState(), true);
            g2.dispose();
        }

        // The point on a state's circle facing (towardX, towardY)
        private int[] onCircle(int cx, int cy, int towardX, int towardY) {
            double dx = towardX - cx;
            double dy = towardY - cy;
            double length = Math.max(1, Math.hypot(dx, dy));
            return new int[] {(int) Math.round(cx + dx / length * R), (int) Math.round(cy + dy / length * R)};
        }

        private void drawState(Graphics2D g2, int x, int y, int number, boolean isFinal) {
            g2.setColor(theme.surface());
            g2.fillOval(x - R, y - R, 2 * R, 2 * R);
            g2.setColor(isFinal ? theme.accent() : theme.text());
            g2.setStroke(new BasicStroke(1.6f));
            g2.drawOval(x - R, y - R, 2 * R, 2 * R);
            if (isFinal) {
                g2.drawOval(x - R + 4, y - R + 4, 2 * R - 8, 2 * R - 8);
            }
            g2.setFont(CODE_FONT.deriveFont(12f));
            String text = String.valueOf(number);
            FontMetrics fm = g2.getFontMetrics();
            g2.drawString(text, x - fm.stringWidth(text) / 2, y + fm.getAscent() / 2 - 2);
            g2.setStroke(new BasicStroke(1.4f));
        }

        // A polyline with an arrowhead at its last point
        private void drawArrow(Graphics2D g2, int[] xs, int[] ys) {
            g2.drawPolyline(xs, ys, xs.length);
            int n = xs.length - 1;
            double angle = Math.atan2(ys[n] - ys[n - 1], xs[n] - xs[n - 1]);
            int size = 8;
            int[] hx = {xs[n], (int) (xs[n] - size * Math.cos(angle - 0.4)), (int) (xs[n] - size * Math.cos(angle + 0.4))};
            int[] hy = {ys[n], (int) (ys[n] - size * Math.sin(angle - 0.4)), (int) (ys[n] - size * Math.sin(angle + 0.4))};
            g2.fillPolygon(hx, hy, 3);
        }
    }

    // ---------- Theme switching ----------

    private void toggleTheme() {
        theme = theme.dark() ? LIGHT : DARK;
        PREFS.putBoolean("darkMode", theme.dark());
        applyTheme();
    }

    // Push colours that Swing components don't read dynamically
    private void applyTheme() {
        themeButton.setText(theme.dark() ? "Light" : "Dark");
        themeButton.revalidate();

        editor.setForeground(theme.text());
        editor.setCaretColor(theme.accent());
        editor.setSelectionColor(theme.selection());
        editor.setSelectedTextColor(null);

        output.setBackground(theme.surface());
        output.setSelectionColor(theme.selection());
        output.setCaretColor(theme.surface());

        for (JTable table : List.of(tokenTable, traceTable, symbolTable, changeTable)) {
            table.setBackground(theme.surface());
            table.setForeground(theme.text());
            table.setGridColor(theme.border());
            table.setSelectionBackground(theme.selection());
            table.setSelectionForeground(theme.text());
            table.getTableHeader().setBackground(theme.surfaceAlt());
        }

        astTree.setBackground(theme.surface());

        for (JScrollPane pane : scrollPanes) {
            pane.getViewport().setBackground(theme.surface());
        }

        highlightSyntax();
        renderOutput();
        if (errorLine != -1) {
            paintErrorLine(errorLine);
        }
        getContentPane().repaint();
    }

    // ---------- Editor behaviour ----------

    private void setupEditor() {
        editor.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) { onEdit(); }

            @Override
            public void removeUpdate(DocumentEvent e) { onEdit(); }

            @Override
            public void changedUpdate(DocumentEvent e) { }
        });

        // Record typing for undo, but ignore colour changes from highlighting
        editor.getDocument().addUndoableEditListener(e -> {
            if (!"style change".equals(e.getEdit().getPresentationName())) {
                undo.addEdit(e.getEdit());
            }
        });

        editor.addCaretListener(e -> {
            Element root = editor.getDocument().getDefaultRootElement();
            int line = root.getElementIndex(e.getDot());
            int col = e.getDot() - root.getElement(line).getStartOffset();
            caretLabel.setText("Ln " + (line + 1) + ", Col " + (col + 1));
            editor.repaint();
            gutter.repaint();
        });

        // Tab inserts four spaces; Enter keeps the current indentation
        editor.getInputMap().put(KeyStroke.getKeyStroke("TAB"), "indent");
        editor.getActionMap().put("indent", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                editor.replaceSelection("    ");
            }
        });
        editor.getInputMap().put(KeyStroke.getKeyStroke("ENTER"), "smartNewline");
        editor.getActionMap().put("smartNewline", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                editor.replaceSelection("\n" + currentIndent());
            }
        });
    }

    private String currentIndent() {
        try {
            Element root = editor.getDocument().getDefaultRootElement();
            Element line = root.getElement(root.getElementIndex(editor.getCaretPosition()));
            String text = editor.getDocument().getText(
                line.getStartOffset(), editor.getCaretPosition() - line.getStartOffset());
            Matcher m = Pattern.compile("^\\s*").matcher(text);
            String indent = m.find() ? m.group() : "";
            return text.trim().endsWith("{") ? indent + "    " : indent;
        } catch (BadLocationException ex) {
            return "";
        }
    }

    private void onEdit() {
        setDirty(true);
        clearErrorLine();
        SwingUtilities.invokeLater(this::highlightSyntax);
        gutter.revalidate();
        gutter.repaint();
    }

    private void setupShortcuts() {
        JRootPane root = getRootPane();
        int ctrl = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
        int shift = InputEvent.SHIFT_DOWN_MASK;
        bind(root, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, ctrl), "run", () -> run(false));
        bind(root, KeyStroke.getKeyStroke(KeyEvent.VK_F5, 0), "run", () -> run(false));
        bind(root, KeyStroke.getKeyStroke(KeyEvent.VK_F6, 0), "interpret", () -> run(true));
        bind(root, KeyStroke.getKeyStroke(KeyEvent.VK_S, ctrl), "save", () -> save(false));
        bind(root, KeyStroke.getKeyStroke(KeyEvent.VK_S, ctrl | shift), "saveAs", () -> save(true));
        bind(root, KeyStroke.getKeyStroke(KeyEvent.VK_T, ctrl | shift), "saveTokens", this::saveTokens);
        bind(root, KeyStroke.getKeyStroke(KeyEvent.VK_O, ctrl), "open", this::chooseAndOpen);
        bind(root, KeyStroke.getKeyStroke(KeyEvent.VK_N, ctrl), "new", this::newFile);
        bind(root, KeyStroke.getKeyStroke(KeyEvent.VK_D, ctrl | shift), "theme", this::toggleTheme);
        bind(root, KeyStroke.getKeyStroke(KeyEvent.VK_Z, ctrl), "undo", () -> {
            if (undo.canUndo()) undo.undo();
        });
        bind(root, KeyStroke.getKeyStroke(KeyEvent.VK_Y, ctrl), "redo", () -> {
            if (undo.canRedo()) undo.redo();
        });
    }

    private void bind(JComponent target, KeyStroke key, String name, Runnable action) {
        target.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(key, name);
        // The editor would otherwise swallow Ctrl+Enter as a newline
        editor.getInputMap().put(key, name);
        AbstractAction wrapped = new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                action.run();
            }
        };
        target.getActionMap().put(name, wrapped);
        editor.getActionMap().put(name, wrapped);
    }

    // ---------- Syntax highlighting ----------

    private static final Pattern TYPES = Pattern.compile("\\b(int|float|bool|string|void)\\b");
    private static final Pattern KEYWORDS = Pattern.compile(
        "\\b(print|read|for|on|stop|skip|return|cache|class|func|snapshot|undo|destroy|" +
        "create|watch|persist|swap|limit|main|per|lim|snap|dest)\\b");
    private static final Pattern LITERALS = Pattern.compile("\\b(true|false|\\d+(\\.\\d+)?)\\b");
    private static final Pattern STRINGS = Pattern.compile("\"[^\"]*\"?");
    private static final Pattern COMMENTS = Pattern.compile("//[^\\n]*|/\\*[\\s\\S]*?(\\*/|$)");

    private static SimpleAttributeSet style(Color color, boolean bold, boolean italic) {
        SimpleAttributeSet set = new SimpleAttributeSet();
        StyleConstants.setForeground(set, color);
        StyleConstants.setBold(set, bold);
        StyleConstants.setItalic(set, italic);
        return set;
    }

    private void highlightSyntax() {
        StyledDocument doc = editor.getStyledDocument();
        String text;
        try {
            text = doc.getText(0, doc.getLength());
        } catch (BadLocationException e) {
            return;
        }
        doc.setCharacterAttributes(0, text.length(), style(theme.text(), false, false), true);
        paint(doc, text, TYPES, style(theme.type(), true, false));
        paint(doc, text, KEYWORDS, style(theme.keyword(), true, false));
        paint(doc, text, LITERALS, style(theme.literal(), false, false));
        paint(doc, text, STRINGS, style(theme.string(), false, false));
        paint(doc, text, COMMENTS, style(theme.comment(), false, true));
    }

    private void paint(StyledDocument doc, String text, Pattern pattern, AttributeSet attrs) {
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            doc.setCharacterAttributes(m.start(), m.end() - m.start(), attrs, true);
        }
    }

    // ---------- Running the lexer, parser and interpreter ----------

    // Thrown from the output stream when the user presses Stop
    private static class StopRequested extends RuntimeException { }

    // Ends a run after the lexer or parser reported errors (they are already printed)
    private static class AnalysisFailed extends RuntimeException {
        AnalysisFailed(String summary) {
            super(summary);
        }
    }

    // Each error followed by the source line it points at, with a caret under the spot
    private static void printErrors(List<ClampzError> errors, String source) {
        for (ClampzError error : errors) {
            System.err.println(error.getMessage());
            String snippet = error.snippet(source);
            if (!snippet.isEmpty()) {
                System.err.println(snippet);
            }
        }
    }

    private enum Stage { LEXER, PARSER, SEMANTIC, INTERPRETER }

    private void run(boolean interpret) {
        if (!runButton.isEnabled()) {
            return;
        }

        String source = editor.getText();
        clearOutput();
        clearErrorLine();
        clearTokens();
        runButton.setEnabled(false);
        interpretButton.setEnabled(false);
        stopButton.setEnabled(true);
        stopRequested = false;
        setStatus(interpret ? "Running\u2026" : "Analyzing\u2026", StatusKind.BUSY);

        String sourceName = currentFile != null ? currentFile.getFileName().toString() : "(unsaved program)";
        // SymbolTable.txt goes next to the program, or in the working folder if it is not saved yet
        Path folder = currentFile != null ? currentFile.toAbsolutePath().getParent() : Path.of("").toAbsolutePath();

        Thread worker = new Thread(() -> execute(source, folder, sourceName, interpret), "clampz-run");
        worker.setDaemon(true);
        worker.start();
    }

    private void execute(String source, Path folder, String sourceName, boolean interpret) {
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        int[] lines = {0};
        boolean[] hadError = {false};

        Consumer<String> toOutput = line -> {
            if (++lines[0] > MAX_OUTPUT_LINES) {
                throw new StopRequested();
            }
            SwingUtilities.invokeLater(() -> append(line, OutKind.NORMAL));
        };
        Consumer<String> toError = line -> {
            hadError[0] = true;
            SwingUtilities.invokeLater(() -> {
                append(line, OutKind.ERROR);
                markErrorLine(line);
            });
        };

        long started = System.nanoTime();
        Stage stage = Stage.LEXER;
        String summary;
        StatusKind summaryKind;
        String tabAfter = "Output";

        try {
            System.setOut(new PrintStream(new LineStream(toOutput), true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(new LineStream(toError), true, StandardCharsets.UTF_8));

            // Stage 1: lexical analysis
            Lexer scanner = new Lexer(source);
            List<Token> tokens = scanner.scanTokens();
            SwingUtilities.invokeLater(() -> {
                lastTokens = tokens;
                lastSourceName = sourceName;
                for (Token t : tokens) {
                    if (t.type != TokenType.EOF) {
                        String remarks = t.error != null ? t.error : t.remarks != null ? t.remarks : "";
                        tokenModel.addRow(new Object[] {t.line, t.lexeme, t.type, t.type.category, remarks});
                    }
                }
                updateTokenTab();
            });
            System.out.println("=== CLAMPZ LEXER ===");
            try {
                Path written = lexer.SymbolTable.write(folder, sourceName, tokens);
                System.out.println("Symbol table written to " + written);
            } catch (IOException e) {
                System.err.println("[File Error] Could not write " + lexer.SymbolTable.FILE_NAME
                    + ": " + e.getMessage());
            }
            List<ClampzError> lexErrors = scanner.getErrors();
            if (lexErrors.isEmpty()) {
                System.out.println("Lexical analysis successful! " + (tokens.size() - 1) + " tokens.");
            } else {
                System.out.println((tokens.size() - 1) + " tokens.");
                printErrors(lexErrors, source);
            }

            // Stage 2: syntax analysis
            stage = Stage.PARSER;
            System.out.println();
            System.out.println("=== CLAMPZ PARSER (AST) ===");
            // The parser reads the symbol table one row (one token) at a time; the trace records each one
            Parser parser = new Parser(lexer.SymbolTable.reader(tokens));
            parser.enableTrace();
            List<Parser.Stmt> statements = parser.parse();
            List<Parser.TraceStep> trace = parser.getTrace();
            boolean traceTruncated = parser.isTraceTruncated();
            SwingUtilities.invokeLater(() -> {
                lastTrace = trace;
                for (Parser.TraceStep step : trace) {
                    String rule = step.rule().contains(" ") ? "(" + step.rule() + ")" : "<" + step.rule() + ">";
                    traceModel.addRow(new Object[] {step.step(), step.row(), step.token().line,
                        step.token().type, step.token().lexeme, "  ".repeat(step.depth()) + rule});
                }
                if (traceTruncated) {
                    traceModel.addRow(new Object[] {null, null, null, null, null,
                        "(trace stops here: the program is too long to trace in full)"});
                }
                updateTraceTab();
            });
            List<ClampzError> parseErrors = ClampzError.withoutKnockOns(lexErrors, parser.getErrors());
            int totalErrors = lexErrors.size() + parseErrors.size();
            if (totalErrors > 0) {
                printErrors(parseErrors, source);
                String counts = totalErrors + (totalErrors == 1 ? " error" : " errors")
                    + " (" + lexErrors.size() + " lexical, " + parseErrors.size() + " syntax)";
                System.err.println();
                System.err.println("Syntax analysis failed: " + counts + ".");
                throw new AnalysisFailed("Syntax analysis failed: " + counts + ".");
            }
            for (int i = 0; i < statements.size(); i++) {
                System.out.println((i + 1) + ". " + statements.get(i).getClass().getSimpleName());
            }
            System.out.println();
            System.out.println("Syntax analysis successful! (0 errors)");
            System.out.println("Total parsed statements: " + statements.size());
            DefaultMutableTreeNode root = buildAst(sourceName, statements);
            SwingUtilities.invokeLater(() -> {
                lastAst = root;
                astStatements = statements.size();
                astModel.setRoot(root);
                setAstExpanded(false);
                updateAstTab();
            });
            tabAfter = "AST";

            // Stage 3: semantic analysis
            stage = Stage.SEMANTIC;
            System.out.println();
            System.out.println("=== CLAMPZ SEMANTIC ANALYZER ===");
            SemanticAnalyzer analyzer = new SemanticAnalyzer();
            analyzer.analyze(statements);
            SymbolTable symbols = analyzer.getTable();
            String symbolText = symbols.formatTable();
            String changeText = symbols.formatChanges();
            List<Object[]> symbolRows = new ArrayList<>();
            int n = 0;
            for (Symbol s : symbols.all) {
                symbolRows.add(new Object[] {++n, s.name, s.kindText(), s.type.toString(), s.scope,
                    s.declaredAt.line, s.limitText(), s.used || s.called ? "yes" : "no", s.valueText()});
            }
            List<Object[]> changeRows = new ArrayList<>();
            for (SymbolTable.Change c : symbols.changes) {
                changeRows.add(new Object[] {c.line(), c.target(), c.before(), c.after(), c.reason()});
            }
            SwingUtilities.invokeLater(() -> {
                lastSymbolText = symbolText;
                lastChangeText = changeText;
                symbolRows.forEach(symbolModel::addRow);
                changeRows.forEach(changeModel::addRow);
                updateSemanticTabs();
            });
            printErrors(analyzer.getErrors(), source);
            for (ClampzError warning : analyzer.getWarnings()) {
                String text = warning.getMessage() + "\n" + warning.snippet(source);
                SwingUtilities.invokeLater(() -> {
                    for (String line : text.split("\n")) {
                        append(line, OutKind.WARNING);
                    }
                });
            }
            int semanticErrors = analyzer.getErrors().size();
            int warningCount = analyzer.getWarnings().size();
            String warningText = warningCount + (warningCount == 1 ? " warning" : " warnings");
            if (semanticErrors > 0) {
                String counts = semanticErrors + (semanticErrors == 1 ? " error, " : " errors, ") + warningText;
                System.err.println();
                System.err.println("Semantic analysis failed: " + counts + ".");
                throw new AnalysisFailed("Semantic analysis failed: " + counts + ".");
            }
            System.out.println("Semantic analysis successful! (0 errors, " + warningText + ")");
            System.out.println("Symbols: " + symbols.all.size() + "  \u00b7  value changes: " + symbols.changes.size());
            tabAfter = warningCount > 0 ? "Output" : "Symbols";

            // Stage 4: interpretation (optional)
            if (interpret) {
                stage = Stage.INTERPRETER;
                tabAfter = "Output";
                System.out.println();
                System.out.println("=== CLAMPZ OUTPUT ===");
                new Interpreter().interpret(statements);
                System.out.println("=====================");
            }

            long ms = (System.nanoTime() - started) / 1_000_000;
            if (hadError[0]) {
                summary = "Finished with errors \u2014 see the Output panel.";
                summaryKind = StatusKind.ERROR;
                tabAfter = "Output";
            } else {
                summary = (interpret ? "Ran" : "Analyzed") + " in " + ms + " ms  \u00b7  "
                    + (tokens.size() - 1) + " tokens  \u00b7  " + statements.size() + " statements  \u00b7  "
                    + symbols.all.size() + " symbols  \u00b7  " + warningText;
                summaryKind = StatusKind.OK;
            }
        } catch (AnalysisFailed e) {
            // Every error is already in the Output panel
            summary = e.getMessage();
            summaryKind = StatusKind.ERROR;
            tabAfter = "Output";
        } catch (StopRequested e) {
            summary = lines[0] > MAX_OUTPUT_LINES
                ? "Stopped: output passed " + MAX_OUTPUT_LINES + " lines (possible infinite loop)."
                : "Stopped by user.";
            summaryKind = StatusKind.ERROR;
        } catch (RuntimeException | StackOverflowError e) {
            // Lexer and parser errors carry their own "Line N" text
            String message = e instanceof StackOverflowError
                ? "[Internal Error] The " + stage.name().toLowerCase() + " ran out of stack space."
                : e.getMessage() != null ? e.getMessage()
                : "[Internal Error] " + e.getClass().getName();
            String prefixed = message.startsWith("[") ? message
                : "[" + switch (stage) {
                    case LEXER -> "Lexer";
                    case PARSER -> "Parser";
                    case SEMANTIC -> "Semantic";
                    case INTERPRETER -> "Runtime";
                } + " Error] " + message;
            SwingUtilities.invokeLater(() -> {
                append(prefixed, OutKind.ERROR);
                markErrorLine(prefixed);
            });
            summary = prefixed;
            summaryKind = StatusKind.ERROR;
            tabAfter = "Output";
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
        }

        String finalSummary = summary;
        StatusKind finalKind = summaryKind;
        String finalTab = tabAfter;
        SwingUtilities.invokeLater(() -> {
            if (outputLines.isEmpty()) {
                append("(no output)", OutKind.MUTED);
            }
            showResultTab(finalTab);
            setStatus(finalSummary, finalKind);
            runButton.setEnabled(true);
            interpretButton.setEnabled(true);
            stopButton.setEnabled(false);
        });
    }

    // ---------- AST view ----------

    // What a tree node shows; line is where to jump on double-click (0 = nowhere)
    private record AstLabel(String field, String kind, String detail, int line) {
        @Override
        public String toString() {
            StringBuilder s = new StringBuilder();
            if (field != null) s.append(field).append(": ");
            if (kind != null) s.append(kind);
            if (detail != null) s.append(kind != null ? "  " : "").append(detail);
            return s.toString();
        }
    }

    private DefaultMutableTreeNode buildAst(String sourceName, List<Parser.Stmt> statements) {
        DefaultMutableTreeNode root = new DefaultMutableTreeNode(
            new AstLabel(null, "Program", sourceName, 0));
        for (Parser.Stmt stmt : statements) {
            root.add(astNode(null, stmt));
        }
        return root;
    }

    // Walks the parser's node classes through their public fields, so new node types show up without changes here
    private DefaultMutableTreeNode astNode(String field, Object value) {
        if (value == null) {
            return new DefaultMutableTreeNode(new AstLabel(field, null, "\u2014", 0));
        }
        if (value instanceof Token token) {
            return new DefaultMutableTreeNode(new AstLabel(field, null, token.lexeme, token.line));
        }
        if (value instanceof List<?> list) {
            DefaultMutableTreeNode node = new DefaultMutableTreeNode(
                new AstLabel(field, null, "[" + list.size() + "]", 0));
            int i = 0;
            for (Object item : list) {
                node.add(astNode(String.valueOf(i++), item));
            }
            return node;
        }
        if (value.getClass().getEnclosingClass() != Parser.class) {
            return new DefaultMutableTreeNode(new AstLabel(field, null, String.valueOf(value), 0));
        }

        List<Field> fields = new ArrayList<>();
        for (Field f : value.getClass().getFields()) {
            if (!Modifier.isStatic(f.getModifiers())) {
                fields.add(f);
            }
        }
        String kind = value.getClass().getSimpleName();
        int line = firstLine(value, 0);

        // Leaf nodes like Literal and Variable read better on one line
        if (fields.size() == 1) {
            Object only = read(fields.get(0), value);
            if (only instanceof Token token) {
                return new DefaultMutableTreeNode(new AstLabel(field, kind, token.lexeme, token.line));
            }
        }
        DefaultMutableTreeNode node = new DefaultMutableTreeNode(
            new AstLabel(field, kind, summary(value), line));
        for (Field f : fields) {
            node.add(astNode(f.getName(), read(f, value)));
        }
        return node;
    }

    // A short name shown beside a node, such as the declared variable or called function
    private String summary(Object node) {
        for (String name : new String[] {"name", "callee", "method", "target", "instanceName", "field"}) {
            try {
                Object value = node.getClass().getField(name).get(node);
                if (value instanceof Token token) {
                    return token.lexeme;
                }
            } catch (ReflectiveOperationException ignored) {
                // This node type has no such field
            }
        }
        return null;
    }

    // The line of the first token inside a node, searched depth-first
    private int firstLine(Object value, int depth) {
        if (value == null || depth > 12) {
            return 0;
        }
        if (value instanceof Token token) {
            return token.line;
        }
        if (value instanceof List<?> list) {
            for (Object item : list) {
                int line = firstLine(item, depth + 1);
                if (line > 0) return line;
            }
            return 0;
        }
        if (value.getClass().getEnclosingClass() != Parser.class) {
            return 0;
        }
        for (Field f : value.getClass().getFields()) {
            if (!Modifier.isStatic(f.getModifiers())) {
                int line = firstLine(read(f, value), depth + 1);
                if (line > 0) return line;
            }
        }
        return 0;
    }

    private static Object read(Field field, Object owner) {
        try {
            return field.get(owner);
        } catch (IllegalAccessException e) {
            return "?";
        }
    }

    private void setAstExpanded(boolean expanded) {
        if (expanded) {
            for (int row = 0; row < astTree.getRowCount(); row++) {
                astTree.expandRow(row);
            }
        } else {
            for (int row = astTree.getRowCount() - 1; row > 0; row--) {
                astTree.collapseRow(row);
            }
            astTree.expandRow(0);
        }
    }

    // Plain-text tree for the saved report
    private void appendTree(StringBuilder out, DefaultMutableTreeNode node, String indent, boolean last, boolean root) {
        out.append(root ? "" : indent + (last ? "\u2514\u2500 " : "\u251c\u2500 ")).append(node.getUserObject()).append("\n");
        String childIndent = root ? "" : indent + (last ? "   " : "\u2502  ");
        for (int i = 0; i < node.getChildCount(); i++) {
            appendTree(out, (DefaultMutableTreeNode) node.getChildAt(i), childIndent,
                i == node.getChildCount() - 1, false);
        }
    }

    // Splits written bytes into lines and hands each one to a consumer
    private class LineStream extends OutputStream {
        private final Consumer<String> sink;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

        LineStream(Consumer<String> sink) {
            this.sink = sink;
        }

        @Override
        public void write(int b) {
            if (stopRequested) {
                throw new StopRequested();
            }
            if (b == '\n') {
                String line = buffer.toString(StandardCharsets.UTF_8);
                buffer.reset();
                sink.accept(line.endsWith("\r") ? line.substring(0, line.length() - 1) : line);
            } else {
                buffer.write(b);
            }
        }
    }

    // ---------- Output panel ----------

    private void append(String text, OutKind kind) {
        OutLine line = new OutLine(text, kind);
        outputLines.add(line);
        insertLine(line);
        output.setCaretPosition(output.getDocument().getLength());
    }

    private void insertLine(OutLine line) {
        SimpleAttributeSet attrs = new SimpleAttributeSet();
        StyleConstants.setForeground(attrs, switch (line.kind()) {
            case NORMAL -> theme.text();
            case ERROR -> theme.error();
            case WARNING -> theme.literal();
            case MUTED -> theme.muted();
        });
        StyleConstants.setItalic(attrs, line.kind() == OutKind.MUTED);
        try {
            Document doc = output.getDocument();
            doc.insertString(doc.getLength(), line.text() + "\n", attrs);
        } catch (BadLocationException ignored) {
            // Appending at the end cannot fail
        }
    }

    // Redraw every output line using the current theme's colours
    private void renderOutput() {
        output.setText("");
        for (OutLine line : outputLines) {
            insertLine(line);
        }
    }

    private void clearOutput() {
        outputLines.clear();
        output.setText("");
    }

    // ---------- Error line marking ----------

    private static final Pattern LINE_NUMBER = Pattern.compile("[Ll]ine (\\d+)");

    private void markErrorLine(String message) {
        Matcher m = LINE_NUMBER.matcher(message);
        if (!m.find() || errorLine != -1) {
            return;
        }
        int line = Integer.parseInt(m.group(1));
        if (paintErrorLine(line)) {
            goToLine(line);
        }
    }

    private boolean paintErrorLine(int line) {
        Element root = editor.getDocument().getDefaultRootElement();
        if (line < 1 || line > root.getElementCount()) {
            return false;
        }
        if (errorHighlight != null) {
            editor.getHighlighter().removeHighlight(errorHighlight);
        }
        Element element = root.getElement(line - 1);
        try {
            errorHighlight = editor.getHighlighter().addHighlight(
                element.getStartOffset(), element.getEndOffset(),
                new DefaultHighlighter.DefaultHighlightPainter(theme.errorBg()));
        } catch (BadLocationException ignored) {
            return false;
        }
        errorLine = line;
        gutter.repaint();
        return true;
    }

    private void clearErrorLine() {
        if (errorHighlight != null) {
            editor.getHighlighter().removeHighlight(errorHighlight);
            errorHighlight = null;
        }
        errorLine = -1;
        gutter.repaint();
    }

    private void goToLine(int line) {
        Element root = editor.getDocument().getDefaultRootElement();
        if (line >= 1 && line <= root.getElementCount()) {
            editor.setCaretPosition(root.getElement(line - 1).getStartOffset());
            editor.requestFocusInWindow();
        }
    }

    // ---------- Files ----------

    private void newFile() {
        if (confirmDiscard()) {
            setEditorText("");
            currentFile = null;
            setDirty(false);
            clearOutput();
            clearTokens();
        }
    }

    private void chooseAndOpen() {
        if (!confirmDiscard()) {
            return;
        }
        JFileChooser chooser = fileChooser();
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            openFile(chooser.getSelectedFile().toPath());
        }
    }

    private void openFile(Path path) {
        try {
            setEditorText(SourceFiles.read(path));
            currentFile = path;
            setDirty(false);
            clearOutput();
            clearTokens();
            setStatus("Opened " + path.getFileName(), StatusKind.MUTED);
        } catch (IOException e) {
            setStatus("Could not open " + path.getFileName(), StatusKind.ERROR);
            showError(e.getMessage());
        }
    }

    // ---------- Drag and drop ----------

    // Accept files dropped anywhere on the window; text drag/paste keeps working in the panes
    private void setupFileDrop() {
        setTransferHandler(fileDropHandler(null));
        editor.setTransferHandler(fileDropHandler(editor.getTransferHandler()));
        output.setTransferHandler(fileDropHandler(output.getTransferHandler()));
        tokenTable.setTransferHandler(fileDropHandler(tokenTable.getTransferHandler()));
        symbolTable.setTransferHandler(fileDropHandler(symbolTable.getTransferHandler()));
        changeTable.setTransferHandler(fileDropHandler(changeTable.getTransferHandler()));
        traceTable.setTransferHandler(fileDropHandler(traceTable.getTransferHandler()));
    }

    private TransferHandler fileDropHandler(TransferHandler fallback) {
        return new TransferHandler() {
            @Override
            public boolean canImport(TransferSupport support) {
                if (support.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                    if (support.isDrop()) {
                        support.setDropAction(COPY);
                    }
                    return true;
                }
                return fallback != null && fallback.canImport(support);
            }

            @Override
            public boolean importData(TransferSupport support) {
                if (!support.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                    return fallback != null && fallback.importData(support);
                }
                List<?> files;
                try {
                    files = (List<?>) support.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
                } catch (UnsupportedFlavorException e) {
                    setStatus("Drop failed: the dragged item is not a file.", StatusKind.ERROR);
                    return false;
                } catch (IOException e) {
                    setStatus("Drop failed: could not read the dragged file list ("
                        + e.getMessage() + ").", StatusKind.ERROR);
                    return false;
                }
                // Defer dialogs until the drag has finished so the OS drop isn't left hanging
                SwingUtilities.invokeLater(() -> openDropped(files));
                return true;
            }

            @Override
            public int getSourceActions(JComponent c) {
                return fallback != null ? fallback.getSourceActions(c) : NONE;
            }

            @Override
            public void exportAsDrag(JComponent comp, InputEvent e, int action) {
                if (fallback != null) {
                    fallback.exportAsDrag(comp, e, action);
                }
            }

            @Override
            public void exportToClipboard(JComponent comp, Clipboard clip, int action) {
                if (fallback != null) {
                    fallback.exportToClipboard(comp, clip, action);
                }
            }
        };
    }

    private void openDropped(List<?> files) {
        if (files.isEmpty()) {
            setStatus("Drop failed: nothing was dropped.", StatusKind.ERROR);
            return;
        }
        Path path = ((File) files.get(0)).toPath();
        if (Files.isDirectory(path)) {
            showError("'" + path.getFileName() + "' is a folder.\nDrop a single "
                + ".clampz or .clz file to open it.");
            return;
        }
        if (!SourceFiles.hasClampzExtension(path)) {
            setStatus("Could not open " + path.getFileName(), StatusKind.ERROR);
            showError(SourceFiles.INVALID_TYPE_MESSAGE);
            return;
        }
        if (!confirmDiscard()) {
            return;
        }
        openFile(path);
        if (files.size() > 1 && path.equals(currentFile)) {
            setStatus("Opened " + path.getFileName() + " \u2014 only one file can be open, so the other "
                + (files.size() - 1) + " dropped file(s) were ignored.", StatusKind.MUTED);
        }
    }

    private boolean save(boolean saveAs) {
        if (currentFile == null || saveAs) {
            JFileChooser chooser = fileChooser();
            if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
                return false;
            }
            Path chosen = chooser.getSelectedFile().toPath();
            if (!SourceFiles.hasClampzExtension(chosen)) {
                chosen = Path.of(chosen + SourceFiles.EXTENSION);
            }
            currentFile = chosen;
        }
        try {
            SourceFiles.write(currentFile, editor.getText());
            setDirty(false);
            setStatus("Saved " + currentFile.getFileName(), StatusKind.MUTED);
            return true;
        } catch (IOException e) {
            setStatus("Could not save " + currentFile.getFileName(), StatusKind.ERROR);
            showError(e.getMessage());
            return false;
        }
    }

    // Clears the token table and the AST, which always come from the same analysis
    private void clearTokens() {
        tokenModel.setRowCount(0);
        lastTokens = null;
        lastAst = null;
        lastSourceName = null;
        astStatements = 0;
        astModel.setRoot(new DefaultMutableTreeNode(new AstLabel(null, "Program", "(not parsed yet)", 0)));
        symbolModel.setRowCount(0);
        changeModel.setRowCount(0);
        traceModel.setRowCount(0);
        lastSymbolText = null;
        lastChangeText = null;
        lastTrace = null;
        updateTokenTab();
        updateAstTab();
        updateTraceTab();
        updateSemanticTabs();
    }

    // Plain-text report of the last analysis: the token table, then the AST if parsing succeeded
    private String formatReport() {
        StringBuilder out = new StringBuilder();
        String rule = "-".repeat(72) + "\n";
        out.append("CLAMPZ ANALYSIS REPORT\n\n");
        out.append(lexer.SymbolTable.format(lastSourceName, lastTokens)).append("\n");
        out.append("ABSTRACT SYNTAX TREE\n").append(rule);
        if (lastAst == null) {
            out.append("(parsing failed; see the error in the Output panel)\n");
        } else {
            appendTree(out, lastAst, "", true, true);
            out.append(rule).append("Total statements: ").append(lastAst.getChildCount()).append("\n");
        }
        if (lastTrace != null) {
            out.append("\\nPARSE TRACE (tokens read one at a time from the symbol table)\\n").append(rule);
            out.append(String.format("%-6s %-5s %-5s %-20s %-20s %s%n",
                "Step", "Row", "Line", "Token", "Lexeme", "Matched by rule"));
            for (Parser.TraceStep step : lastTrace) {
                String name = step.rule().contains(" ") ? "(" + step.rule() + ")" : "<" + step.rule() + ">";
                out.append(String.format("%-6d %-5d %-5d %-20s %-20s %s%s%n", step.step(), step.row(),
                    step.token().line, step.token().type, step.token().lexeme.replaceAll("\\\\s+", " "),
                    "  ".repeat(step.depth()), name));
            }
        }
        if (lastSymbolText != null) {
            out.append("\\nSYMBOL TABLE\\n").append(lastSymbolText);
            out.append("\\nCHANGES IN SYMBOL TABLE VALUES\\n").append(lastChangeText);
        }
        return out.toString();
    }

    // Save the tokens and AST from the last analysis as a text file
    private void saveTokens() {
        if (lastTokens == null) {
            setStatus("Nothing to save yet \u2014 press Analyze first.", StatusKind.ERROR);
            return;
        }
        Path dir = currentFile != null ? currentFile.toAbsolutePath().getParent() : Path.of("");
        String base = currentFile != null
            ? currentFile.getFileName().toString().replaceFirst("(?i)\\.(clampz|clz)$", "") + "_report.txt"
            : "ParserReport.txt";
        JFileChooser chooser = new JFileChooser(Files.isDirectory(dir) ? dir.toFile() : null);
        chooser.setFileFilter(new FileNameExtensionFilter("Text files (*.txt)", "txt"));
        chooser.setSelectedFile(dir.toAbsolutePath().resolve(base).toFile());
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        Path chosen = chooser.getSelectedFile().toPath();
        if (!chosen.getFileName().toString().toLowerCase().endsWith(".txt")) {
            chosen = Path.of(chosen + ".txt");
        }
        if (Files.exists(chosen) && JOptionPane.showConfirmDialog(this,
                chosen.getFileName() + " already exists. Replace it?", "Replace file",
                JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.YES_OPTION) {
            return;
        }
        try {
            SourceFiles.write(chosen, formatReport());
            setStatus("Report saved to " + chosen.toAbsolutePath(), StatusKind.OK);
        } catch (IOException e) {
            setStatus("Could not save the report to " + chosen.getFileName(), StatusKind.ERROR);
            showError(e.getMessage());
        }
    }

    private JFileChooser fileChooser() {
        Path dir = currentFile != null ? currentFile.toAbsolutePath().getParent() : Path.of("programs");
        JFileChooser chooser = new JFileChooser(Files.isDirectory(dir) ? dir.toFile() : null);
        // The filter can be bypassed with "All Files", so SourceFiles.read() still checks the extension
        chooser.setFileFilter(new FileNameExtensionFilter("CLAMPZ files", "clampz", "clz"));
        return chooser;
    }

    // Ask before throwing away unsaved changes
    private boolean confirmDiscard() {
        if (!dirty) {
            return true;
        }
        int choice = JOptionPane.showConfirmDialog(this,
            "Save changes to " + displayName() + "?", "Unsaved changes",
            JOptionPane.YES_NO_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (choice == JOptionPane.YES_OPTION) {
            return save(false);
        }
        return choice == JOptionPane.NO_OPTION;
    }

    // ---------- Helpers ----------

    private void setEditorText(String text) {
        editor.setText(text.replace("\r\n", "\n"));
        editor.setCaretPosition(0);
        undo.discardAllEdits();
        highlightSyntax();
    }

    private void setDirty(boolean value) {
        dirty = value;
        fileLabel.setText(displayName() + (dirty ? " *" : ""));
        Path folder = currentFile != null ? currentFile.toAbsolutePath().getParent() : null;
        Path cwd = Path.of("").toAbsolutePath();
        // Show folders inside the working directory relative to it, so the strip stays short
        pathLabel.setText(folder == null ? "not saved"
            : folder.startsWith(cwd) ? "./" + cwd.relativize(folder).toString().replace('\\', '/')
            : folder.toString());
        setTitle(displayName() + (dirty ? "*" : "") + " - CLAMPZ");
    }

    private String displayName() {
        return currentFile != null ? currentFile.getFileName().toString() : "untitled.clampz";
    }

    private void setStatus(String text, StatusKind kind) {
        statusKind = kind;
        modeTag.setText(switch (kind) {
            case MUTED -> "READY";
            case BUSY -> "PARSING";
            case OK -> "DONE";
            case ERROR -> "ERROR";
        });
        status.setText(text);
        modeTag.repaint();
        status.repaint();
    }

    private Color statusColor(Theme t) {
        if (statusKind == null) {
            return t.muted();
        }
        return switch (statusKind) {
            case MUTED -> t.muted();
            case BUSY -> t.accent();
            case OK -> t.ok();
            case ERROR -> t.error();
        };
    }

    private void showError(String message) {
        JOptionPane.showMessageDialog(this, message, "CLAMPZ", JOptionPane.ERROR_MESSAGE);
    }

    private static Graphics2D antialiased(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
            RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB);
        return g2;
    }

    // ---------- Themed building blocks ----------

    // A panel whose background follows the current theme
    private JPanel themedPanel(LayoutManager layout, Function<Theme, Color> background) {
        return new JPanel(layout) {
            @Override
            public Color getBackground() {
                return theme == null ? super.getBackground() : background.apply(theme);
            }
        };
    }

    // A horizontal row of components with a themed background
    private JPanel row(Function<Theme, Color> background) {
        JPanel panel = themedPanel(null, background);
        panel.setLayout(new BoxLayout(panel, BoxLayout.X_AXIS));
        return panel;
    }

    // A label whose text colour follows the current theme
    private JLabel themedLabel(String text, Function<Theme, Color> foreground) {
        return new JLabel(text) {
            @Override
            public Color getForeground() {
                return theme == null ? super.getForeground() : foreground.apply(theme);
            }
        };
    }

    private FlatButton menu(String text, String tip, Runnable action) {
        FlatButton button = new FlatButton(text, null, Kind.MENU);
        button.setToolTipText(tip);
        button.addActionListener(e -> action.run());
        return button;
    }

    private JScrollPane scroll(JComponent view, Function<Theme, Color> background) {
        JScrollPane pane = new JScrollPane(view);
        pane.setBorder(BorderFactory.createEmptyBorder());
        pane.getVerticalScrollBar().setUI(new ThinScrollBarUI());
        pane.getHorizontalScrollBar().setUI(new ThinScrollBarUI());
        pane.getVerticalScrollBar().setPreferredSize(new Dimension(12, 12));
        pane.getHorizontalScrollBar().setPreferredSize(new Dimension(12, 12));
        pane.getVerticalScrollBar().setUnitIncrement(16);
        pane.setCorner(ScrollPaneConstants.LOWER_RIGHT_CORNER, themedPanel(null, background));
        pane.setCorner(ScrollPaneConstants.LOWER_LEFT_CORNER, themedPanel(null, background));
        pane.setCorner(ScrollPaneConstants.UPPER_RIGHT_CORNER, themedPanel(null, Theme::surfaceAlt));
        scrollPanes.add(pane);
        return pane;
    }

    // A 1px themed line on the top and/or bottom edge
    private class SideBorder extends AbstractBorder {
        private final boolean top;
        private final boolean bottom;

        SideBorder(boolean top, boolean bottom) {
            this.top = top;
            this.bottom = bottom;
        }

        @Override
        public void paintBorder(Component c, Graphics g, int x, int y, int width, int height) {
            g.setColor(theme.border());
            if (top) g.fillRect(x, y, width, 1);
            if (bottom) g.fillRect(x, y + height - 1, width, 1);
        }

        @Override
        public Insets getBorderInsets(Component c) {
            return new Insets(top ? 1 : 0, 0, bottom ? 1 : 0, 0);
        }
    }

    private enum Kind { MENU, PRIMARY, TAB }

    // Flat square-cornered button painted by hand so it matches both themes
    private class FlatButton extends JButton {
        private static final int HINT_GAP = 12;

        private final Kind kind;
        // Faded keyboard shortcut drawn after the label, or null
        private final String hint;
        boolean selected;

        FlatButton(String text, String hint, Kind kind) {
            super(text);
            this.kind = kind;
            this.hint = hint;
            setFont(switch (kind) {
                case PRIMARY -> UI_FONT.deriveFont(Font.BOLD, 13f);
                case TAB -> LABEL_FONT;
                case MENU -> UI_FONT;
            });
            setBorder(switch (kind) {
                case PRIMARY -> BorderFactory.createEmptyBorder(6, 14, 6, 12);
                case TAB -> BorderFactory.createEmptyBorder(9, 0, 9, 0);
                case MENU -> BorderFactory.createEmptyBorder(5, 9, 5, 9);
            });
            setOpaque(false);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setFocusable(false);
            setRolloverEnabled(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }

        private Font hintFont() {
            return CODE_FONT.deriveFont(11f);
        }

        private int contentWidth(FontMetrics fm) {
            int width = fm.stringWidth(getText());
            if (hint != null) {
                width += HINT_GAP + getFontMetrics(hintFont()).stringWidth(hint);
            }
            return width;
        }

        @Override
        public Dimension getPreferredSize() {
            FontMetrics fm = getFontMetrics(getFont());
            Insets in = getInsets();
            return new Dimension(contentWidth(fm) + in.left + in.right,
                fm.getHeight() + in.top + in.bottom);
        }

        @Override
        public Dimension getMaximumSize() {
            return getPreferredSize();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = antialiased(g);
            ButtonModel model = getModel();
            boolean hover = model.isRollover() && isEnabled();
            boolean pressed = model.isPressed() && isEnabled();

            Color fill = null;
            Color fg;
            switch (kind) {
                case PRIMARY -> {
                    fill = pressed ? mix(theme.accent(), Color.BLACK, 0.18)
                        : hover ? mix(theme.accent(), Color.BLACK, 0.08) : theme.accent();
                    fg = theme.onAccent();
                }
                case TAB -> fg = selected || hover ? theme.text() : theme.muted();
                default -> {
                    fill = pressed ? theme.pressed() : hover ? theme.hover() : null;
                    fg = theme.text();
                }
            }

            if (!isEnabled()) {
                g2.setComposite(AlphaComposite.SrcOver.derive(0.35f));
            }
            if (fill != null) {
                g2.setColor(fill);
                g2.fillRect(0, 0, getWidth(), getHeight());
            }
            if (kind == Kind.TAB && selected) {
                g2.setColor(theme.accent());
                g2.fillRect(0, getHeight() - 2, getWidth(), 2);
            }

            FontMetrics fm = g2.getFontMetrics(getFont());
            int x = kind == Kind.PRIMARY ? getInsets().left : (getWidth() - contentWidth(fm)) / 2;
            int baseline = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
            g2.setColor(fg);
            g2.setFont(getFont());
            g2.drawString(getText(), x, baseline);
            if (hint != null) {
                g2.setFont(hintFont());
                g2.setColor(new Color(fg.getRed(), fg.getGreen(), fg.getBlue(), 150));
                g2.drawString(hint, x + fm.stringWidth(getText()) + HINT_GAP, baseline);
            }
            g2.dispose();
        }
    }

    // Thin upright line separating groups in the header
    private class VerticalRule extends JComponent {
        @Override
        public Dimension getPreferredSize() {
            return new Dimension(1, 18);
        }

        @Override
        public Dimension getMaximumSize() {
            return getPreferredSize();
        }

        @Override
        protected void paintComponent(Graphics g) {
            g.setColor(theme.border());
            g.fillRect(0, 0, 1, getHeight());
        }
    }

    // ---------- Scrollbars and table ----------

    // Slim scrollbar without arrow buttons
    private class ThinScrollBarUI extends BasicScrollBarUI {
        @Override
        protected JButton createDecreaseButton(int orientation) {
            return zeroButton();
        }

        @Override
        protected JButton createIncreaseButton(int orientation) {
            return zeroButton();
        }

        private JButton zeroButton() {
            JButton button = new JButton();
            button.setPreferredSize(new Dimension(0, 0));
            return button;
        }

        @Override
        protected void paintTrack(Graphics g, JComponent c, Rectangle r) {
            g.setColor(theme.surface());
            g.fillRect(r.x, r.y, r.width, r.height);
        }

        @Override
        protected void paintThumb(Graphics g, JComponent c, Rectangle r) {
            if (r.isEmpty()) {
                return;
            }
            Graphics2D g2 = antialiased(g);
            int alpha = isThumbRollover() || isDragging ? 90 : 50;
            g2.setColor(theme.dark() ? new Color(255, 255, 255, alpha) : new Color(0, 0, 0, alpha));
            g2.fillRect(r.x + 4, r.y + 2, r.width - 8, r.height - 4);
            g2.dispose();
        }
    }

    private class HeaderRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(
                JTable table, Object value, boolean selected, boolean focused, int row, int col) {
            super.getTableCellRendererComponent(
                table, value == null ? "" : value.toString().toUpperCase(), false, false, row, col);
            setFont(LABEL_FONT);
            setBackground(theme.surface());
            setForeground(theme.muted());
            setHorizontalAlignment(col == 0 ? RIGHT : LEFT);
            setBorder(BorderFactory.createCompoundBorder(
                new SideBorder(false, true), BorderFactory.createEmptyBorder(7, 12, 7, 12)));
            return this;
        }
    }

    // Table cells coloured per column by the current theme; the given columns are right-aligned numbers
    private class CellRenderer extends DefaultTableCellRenderer {
        private final java.util.function.IntFunction<Color> columnColor;
        private final List<Integer> rightAligned;

        CellRenderer(java.util.function.IntFunction<Color> columnColor, Integer... rightAligned) {
            this.columnColor = columnColor;
            this.rightAligned = List.of(rightAligned);
        }

        @Override
        public Component getTableCellRendererComponent(
                JTable table, Object value, boolean selected, boolean focused, int row, int col) {
            super.getTableCellRendererComponent(table, value, selected, false, row, col);
            setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 12));
            // Faint banding every other row keeps long tables readable without grid lines
            setBackground(selected ? theme.selection()
                : row % 2 == 1 ? theme.surfaceAlt() : theme.surface());
            setHorizontalAlignment(rightAligned.contains(col) ? RIGHT : LEFT);
            setForeground(columnColor.apply(col));
            setToolTipText(value == null ? null : value.toString());
            return this;
        }
    }

    // Node kind in the keyword colour, field names muted, values in the text colour
    private class AstRenderer extends DefaultTreeCellRenderer {
        @Override
        public Component getTreeCellRendererComponent(JTree tree, Object value, boolean selected,
                boolean expanded, boolean leaf, int row, boolean focused) {
            super.getTreeCellRendererComponent(tree, value, selected, expanded, leaf, row, false);
            setIcon(null);
            setBackgroundNonSelectionColor(theme.surface());
            setBackgroundSelectionColor(theme.selection());
            setBorderSelectionColor(null);
            setOpaque(false);
            Object user = value instanceof DefaultMutableTreeNode node ? node.getUserObject() : value;
            if (user instanceof AstLabel label) {
                setText("<html>" + coloured(label.field() == null ? null : label.field() + ":", theme.muted())
                    + coloured(label.kind(), theme.keyword(), true)
                    + coloured(label.detail(), label.kind() == null ? theme.text() : theme.literal())
                    + (label.line() > 0 && !leaf ? coloured("  line " + label.line(), theme.comment()) : "")
                    + "</html>");
            } else {
                setForeground(theme.text());
            }
            return this;
        }

        private String coloured(String text, Color color) {
            return coloured(text, color, false);
        }

        private String coloured(String text, Color color, boolean bold) {
            if (text == null) {
                return "";
            }
            String escaped = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
            String body = String.format("<span style='color:#%06x'>%s</span>&nbsp;",
                color.getRGB() & 0xFFFFFF, escaped);
            return bold ? "<b>" + body + "</b>" : body;
        }
    }

    // Draws line numbers beside the editor, marking the current and error lines
    private class LineGutter extends JComponent {

        LineGutter() {
            setFont(CODE_FONT.deriveFont(12f));
        }

        @Override
        public Dimension getPreferredSize() {
            int lines = editor.getDocument().getDefaultRootElement().getElementCount();
            int digits = Math.max(3, String.valueOf(lines).length());
            int width = getFontMetrics(getFont()).charWidth('0') * digits + 22;
            return new Dimension(width, editor.getPreferredSize().height);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = antialiased(g);
            Rectangle clip = g.getClipBounds();
            g2.setColor(theme.surfaceAlt());
            g2.fillRect(clip.x, clip.y, clip.width, clip.height);
            g2.setColor(theme.border());
            g2.fillRect(getWidth() - 1, clip.y, 1, clip.height);

            Element root = editor.getDocument().getDefaultRootElement();
            int first = root.getElementIndex(editor.viewToModel2D(new Point(0, clip.y)));
            int last = root.getElementIndex(editor.viewToModel2D(new Point(0, clip.y + clip.height)));
            int caretLine = root.getElementIndex(editor.getCaretPosition()) + 1;

            FontMetrics fm = g2.getFontMetrics(getFont());
            int editorAscent = editor.getFontMetrics(CODE_FONT).getAscent();

            for (int i = first; i <= last; i++) {
                try {
                    Rectangle2D r = editor.modelToView2D(root.getElement(i).getStartOffset());
                    int line = i + 1;
                    String number = String.valueOf(line);
                    if (line == errorLine) {
                        g2.setColor(theme.error());
                        g2.fillRect(0, (int) r.getY(), 3, (int) r.getHeight());
                    }
                    g2.setColor(line == errorLine ? theme.error()
                        : line == caretLine ? theme.text() : theme.comment());
                    g2.setFont(line == errorLine || line == caretLine
                        ? getFont().deriveFont(Font.BOLD) : getFont());
                    int x = getWidth() - fm.stringWidth(number) - 10;
                    g2.drawString(number, x, (int) r.getY() + editorAscent);
                } catch (BadLocationException ignored) {
                    // Line vanished while painting
                }
            }
            g2.dispose();
        }
    }
}
