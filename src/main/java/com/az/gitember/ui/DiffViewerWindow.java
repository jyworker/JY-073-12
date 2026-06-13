package com.az.gitember.ui;

import com.az.gitember.component.RLeftTextScrollPane;
import com.az.gitember.component.RRightTextScrollPane;
import com.az.gitember.data.ScmRevisionInformation;
import com.az.gitember.service.Context;
import com.az.gitember.service.GitemberUtil;
import com.az.gitember.ui.misc.Util;
import org.eclipse.jgit.diff.*;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.AddCommand;
import org.eclipse.jgit.lib.Repository;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rtextarea.RTextScrollPane;
import org.kordamp.ikonli.fontawesome5.FontAwesomeSolid;

import javax.swing.*;
import javax.swing.border.Border;
import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.awt.dnd.*;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Side-by-side diff viewer using JGit's HISTOGRAM diff algorithm
 * with RSyntaxTextArea for syntax highlighting and no line wrapping.
 */
public class DiffViewerWindow extends JFrame {

    private static final Logger log = Logger.getLogger(DiffViewerWindow.class.getName());

    private RSyntaxTextArea oldPane;
    private RSyntaxTextArea newPane;
    private RLeftTextScrollPane leftScroll;
    private RRightTextScrollPane rightScroll;
    private final JComboBox<RevisionItem> oldCombo;
    private final JComboBox<RevisionItem> newCombo;
    private JLabel diffInfoLabel;
    private JButton prevBtn;
    private JButton nextBtn;
    private final String fileName;
    private DiffConnectorPanel centerPanel;

    private DiffOverviewPanel overviewPanel;
    private SearchBar searchBar;

    private EditList editList;
    private int currentDiff = -1;
    private String oldText;
    private String newText;

    // Editable / arbitrary-compare mode
    private boolean editableMode = false;
    private boolean loadingFile  = false;
    private Timer   debounce;

    // Inline edit mode for diff views
    private boolean inlineEditMode = false;
    private JButton editToggleBtn;
    private JButton saveBtn;
    private JButton stageBtn;
    private JButton stageSelectedBtn;
    private JButton revertBtn;
    private BitSet selectedEdits = new BitSet();
    private Timer editDebounce;
    private String originalNewText;



    // ---- Constructors ----

    public DiffViewerWindow(String fileName, List<ScmRevisionInformation> fileRevisions,
                            String oldSha, String newSha) {
        this.fileName = fileName;
        setTitle("Diff: " + fileName);
        initCommon(SyntaxStyleUtil.getSyntaxStyle(fileName));

        // Revision combo boxes
        oldCombo = new JComboBox<>();
        newCombo = new JComboBox<>();
        if (fileRevisions != null) {
            for (ScmRevisionInformation rev : fileRevisions) {
                RevisionItem item = new RevisionItem(rev);
                oldCombo.addItem(item);
                newCombo.addItem(item);
            }
        }
        selectRevision(oldCombo, oldSha);
        selectRevision(newCombo, newSha);
        oldCombo.addActionListener(e -> loadAndDiff());
        newCombo.addActionListener(e -> loadAndDiff());

        // Row 1: combo boxes stretch to fill their respective editor panes (45%/10%/45%)
        JPanel combosRow = new JPanel(new GridBagLayout());
        combosRow.setBorder(BorderFactory.createEmptyBorder(4, 4, 2, 4));
        GridBagConstraints g = new GridBagConstraints();
        g.gridy = 0;
        g.insets = new Insets(0, 3, 0, 3);

        g.gridx = 0; g.weightx = 0;    g.fill = GridBagConstraints.NONE;
        combosRow.add(new JLabel("Old:"), g);
        g.gridx = 1; g.weightx = 0.45; g.fill = GridBagConstraints.HORIZONTAL;
        combosRow.add(oldCombo, g);
        // spacer that matches the connector-panel column
        g.gridx = 2; g.weightx = 0.10; g.fill = GridBagConstraints.HORIZONTAL;
        combosRow.add(new JLabel("New:"), g);
        g.gridx = 3; g.weightx = 0.45; g.fill = GridBagConstraints.HORIZONTAL;
        combosRow.add(newCombo, g);

        // Row 2: navigation centered
        JPanel toolbar = new JPanel();
        toolbar.setLayout(new BoxLayout(toolbar, BoxLayout.Y_AXIS));
        toolbar.add(combosRow);
        toolbar.add(buildNavPanel());

        setupContentPane(toolbar,
                headerPanel(" Old revision", leftScroll),
                headerPanel(" New revision (editable)", rightScroll));

        setupInlineEditListeners();

        loadAndDiff();
    }

    /**
     * Constructor for branch-to-branch file diff.
     * Both content strings are provided directly — no revision combos shown.
     */
    public DiffViewerWindow(String fileName,
                            String leftLabel,  String leftContent,
                            String rightLabel, String rightContent) {
        this.fileName = fileName;
        setTitle("Diff: " + fileName + " (" + leftLabel + " / " + rightLabel + ")");
        initCommon(SyntaxStyleUtil.getSyntaxStyle(fileName));
        oldCombo = null;
        newCombo = null;

        setupContentPane(buildNavPanel(),
                headerPanel(" " + leftLabel, leftScroll),
                headerPanel(" " + rightLabel + " (editable)", rightScroll));

        setupInlineEditListeners();

        this.oldText = leftContent;
        this.newText = rightContent;
        this.originalNewText = rightContent;
        computeAndDisplayDiff();
    }

    /**
     * Constructor for diff with disk (no revision combos).
     */
    public DiffViewerWindow(String fileName, String commitSha,
                            String commitContent, String diskContent) {
        this.fileName = fileName;
        setTitle("Diff with disk: " + fileName);
        initCommon(SyntaxStyleUtil.getSyntaxStyle(fileName));
        oldCombo = null;
        newCombo = null;

        String shortSha = commitSha.length() > 8 ? commitSha.substring(0, 8) : commitSha;
        setupContentPane(buildNavPanel(),
                headerPanel(" Commit: " + shortSha, leftScroll),
                headerPanel(" Working directory (editable)", rightScroll));

        setupInlineEditListeners();

        this.oldText = commitContent;
        this.newText = diskContent;
        this.originalNewText = diskContent;
        computeAndDisplayDiff();
    }

    /**
     * Opens an empty, fully editable compare window (F7 / Compare Files).
     * <ul>
     *   <li>Both panes are editable – type or paste any text.</li>
     *   <li>Drop a file onto a pane or its path field to load it.</li>
     *   <li>Click Browse to pick a file from disk.</li>
     *   <li>Diff is recomputed automatically (400 ms debounce).</li>
     * </ul>
     */
    public DiffViewerWindow() {
        this.fileName = "";
        setTitle("Compare");
        initCommon(RSyntaxTextArea.SYNTAX_STYLE_NONE);
        oldCombo = null;
        newCombo = null;
        editableMode = true;

        oldPane.setEditable(true);
        newPane.setEditable(true);
        oldPane.setHighlightCurrentLine(true);
        newPane.setHighlightCurrentLine(true);

        debounce = new Timer(400, e -> computeAndDisplayDiff());
        debounce.setRepeats(false);

        javax.swing.event.DocumentListener autoRecompute = new javax.swing.event.DocumentListener() {
            private void trigger() { if (!loadingFile) debounce.restart(); }
            public void insertUpdate(javax.swing.event.DocumentEvent e)  { trigger(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e)  { trigger(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { trigger(); }
        };
        oldPane.getDocument().addDocumentListener(autoRecompute);
        newPane.getDocument().addDocumentListener(autoRecompute);

        JTextField leftPathField  = pathField();
        JTextField rightPathField = pathField();

        setupDropOnField(leftPathField,  oldPane);
        setupDropOnField(rightPathField, newPane);
        setupDropOnEditor(oldPane, leftPathField);
        setupDropOnEditor(newPane, rightPathField);

        JButton browseLeft  = new JButton("Browse…");
        JButton browseRight = new JButton("Browse…");
        browseLeft .addActionListener(e -> browseAndLoad(leftPathField,  oldPane));
        browseRight.addActionListener(e -> browseAndLoad(rightPathField, newPane));

        setupContentPane(
                buildNavPanel(),
                buildEditableHeader(leftPathField,  browseLeft,  leftScroll),
                buildEditableHeader(rightPathField, browseRight, rightScroll));
    }

    // ---- Private init helpers ----

    @Override
    public void setVisible(boolean visible) {
        super.setVisible(visible);
        if (visible) {
            toFront();
            requestFocus();
        }
    }

    /** Initializes all shared components. Must be called first in every constructor. */
    private void initCommon(String syntaxStyle) {
        setSize(1200, 700);
        setLocationRelativeTo(Context.getMainFrame());
        setIconImages(Util.appIcons());

        oldPane = createEditor(syntaxStyle);
        newPane = createEditor(syntaxStyle);

        leftScroll = new RLeftTextScrollPane(oldPane);
        leftScroll.setFoldIndicatorEnabled(false);
        rightScroll = new RRightTextScrollPane(newPane);
        rightScroll.setFoldIndicatorEnabled(false);
        centerPanel  = new DiffConnectorPanel();
        overviewPanel = new DiffOverviewPanel();
        overviewPanel.setOnJump(offset -> {
            JScrollBar bar = leftScroll.getVerticalScrollBar();
            // offset is in [0,1] relative to total content (max), not scrollable range
            int max    = bar.getMaximum();
            int extent = bar.getModel().getExtent();
            int value  = (int) Math.round(offset * max);
            bar.setValue(Math.max(0, Math.min(value, max - extent)));
            // rightScroll syncs automatically via syncScroll()
        });
        leftScroll.getVerticalScrollBar().addAdjustmentListener(e -> updateOverviewViewport());
        leftScroll.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(java.awt.event.ComponentEvent e) {
                updateOverviewViewport();
            }
        });
        syncScroll(leftScroll, rightScroll);

        prevBtn = Util.createButton("Prev", "Previous difference", FontAwesomeSolid.ARROW_UP);
        prevBtn.setEnabled(false);
        prevBtn.addActionListener(e -> navigateDiff(-1));

        nextBtn = Util.createButton("Next", "Next difference",  FontAwesomeSolid.ARROW_DOWN);
        nextBtn.setEnabled(false);
        nextBtn.addActionListener(e -> navigateDiff(1));

        diffInfoLabel = new JLabel("");

        searchBar = new SearchBar(oldPane, newPane);

        editToggleBtn = Util.createButton("Edit", "Toggle edit mode", FontAwesomeSolid.EDIT);
        editToggleBtn.addActionListener(e -> toggleInlineEditMode());

        saveBtn = Util.createButton("Save", "Save changes to disk", FontAwesomeSolid.SAVE);
        saveBtn.setEnabled(false);
        saveBtn.addActionListener(e -> saveChangesToDisk());

        stageBtn = Util.createButton("Stage All", "Stage all changes", FontAwesomeSolid.PLUS);
        stageBtn.setEnabled(false);
        stageBtn.addActionListener(e -> stageAllChanges());

        stageSelectedBtn = Util.createButton("Stage Selected", "Stage selected changes only", FontAwesomeSolid.CHECK);
        stageSelectedBtn.setEnabled(false);
        stageSelectedBtn.addActionListener(e -> stageSelectedChanges());

        revertBtn = Util.createButton("Revert", "Revert all changes", FontAwesomeSolid.UNDO);
        revertBtn.setEnabled(false);
        revertBtn.addActionListener(e -> revertAllChanges());

        editDebounce = new Timer(300, e -> {
            if (inlineEditMode && !loadingFile) {
                computeAndDisplayDiff();
                updateEditButtonsState();
            }
        });
        editDebounce.setRepeats(false);
    }

    /** Centered navigation row: Prev / Next / diff-info label + edit buttons. */
    private JPanel buildNavPanel() {
        JPanel nav = new JPanel(new BorderLayout(6, 4));

        JPanel leftPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        leftPanel.add(editToggleBtn);
        leftPanel.add(saveBtn);
        leftPanel.add(revertBtn);

        JPanel centerPanel = new JPanel(new FlowLayout(FlowLayout.CENTER, 6, 0));
        centerPanel.add(prevBtn);
        centerPanel.add(nextBtn);
        centerPanel.add(Box.createHorizontalStrut(10));
        centerPanel.add(diffInfoLabel);

        JPanel rightPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        rightPanel.add(stageSelectedBtn);
        rightPanel.add(stageBtn);

        nav.add(leftPanel, BorderLayout.WEST);
        nav.add(centerPanel, BorderLayout.CENTER);
        nav.add(rightPanel, BorderLayout.EAST);

        return nav;
    }

    /** Wraps a scroll pane in a titled panel. */
    private static JPanel headerPanel(String title, JComponent content) {
        JPanel panel = new JPanel(new BorderLayout());
        panel.add(new JLabel(title), BorderLayout.NORTH);
        panel.add(content, BorderLayout.CENTER);
        return panel;
    }

    /** Assembles toolbar + diff panel into the content pane. */
    private void setupContentPane(JPanel toolbar, JPanel leftPanel, JPanel rightPanel) {
        JPanel northPanel = new JPanel(new BorderLayout());
        northPanel.add(toolbar,    BorderLayout.NORTH);
        northPanel.add(searchBar,  BorderLayout.SOUTH);

        getContentPane().setLayout(new BorderLayout());
        getContentPane().add(northPanel,                            BorderLayout.NORTH);
        getContentPane().add(buildDiffPanel(leftPanel, rightPanel), BorderLayout.CENTER);

        // Ctrl/Cmd+F → open search bar
        KeyStroke ctrlF = KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_F,
                java.awt.Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx());
        getRootPane().registerKeyboardAction(
                e -> searchBar.activate(), ctrlF, JComponent.WHEN_IN_FOCUSED_WINDOW);

        Util.bindEscapeToDispose(this);
    }

    // ---- Layout ----

    private JPanel buildDiffPanel(JPanel leftPanel, JPanel rightPanel) {
        centerPanel.setPreferredSize(new Dimension(40, 0));
        centerPanel.setMinimumSize(new Dimension(40, 0));

        // Repaint center panel on scroll so connectors track line positions
        leftScroll.getVerticalScrollBar() .addAdjustmentListener(e -> centerPanel.repaint());
        rightScroll.getVerticalScrollBar().addAdjustmentListener(e -> centerPanel.repaint());

        // Neutralise preferred sizes so GridBagLayout distributes space by weight only.
        // Without this, panels whose header labels have different text lengths end up
        // with different preferred widths, causing unequal pane sizes even with equal weights.
        Dimension zero = new Dimension(0, 0);
        leftPanel.setPreferredSize(zero);
        rightPanel.setPreferredSize(zero);

        // Layout: left(43%) | connectors(9%) | right(43%) | overview(fixed preferred width)
        JPanel panel = new JPanel(new GridBagLayout());
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.fill  = GridBagConstraints.BOTH;
        gbc.gridy = 0;
        gbc.weighty = 1.0;

        gbc.gridx = 0; gbc.weightx = 0.43;
        panel.add(leftPanel, gbc);
        gbc.gridx = 1; gbc.weightx = 0.09;
        panel.add(centerPanel, gbc);
        gbc.gridx = 2; gbc.weightx = 0.43;
        panel.add(rightPanel, gbc);
        gbc.gridx = 3; gbc.weightx = 0.0;   // fixed preferred width
        panel.add(overviewWithHeader(overviewPanel), gbc);
        return panel;
    }

    private JPanel overviewWithHeader(DiffOverviewPanel overviewPanel) {
        JPanel row = new JPanel(new BorderLayout(4, 0));
        row.add(new JLabel("    "),  BorderLayout.NORTH);
        row.add(overviewPanel,  BorderLayout.CENTER);
        return row;
    }

    private void updateOverviewViewport() {
        JScrollBar bar = leftScroll.getVerticalScrollBar();
        int value  = bar.getValue();
        int extent = bar.getModel().getExtent();
        int max    = bar.getMaximum();
        // Both offset and size must use the same denominator (max = total content height)
        // so that offset + size == 1.0 exactly when scrolled to the very bottom.
        double offset = max > 0 ? (double) value  / max : 0.0;
        double size   = max > 0 ? (double) extent / max : 1.0;
        overviewPanel.setViewport(offset, size);
    }

    private RSyntaxTextArea createEditor(String syntaxStyle) {
        RSyntaxTextArea area = new RSyntaxTextArea();
        area.setSyntaxEditingStyle(syntaxStyle);
        area.setEditable(false);
        area.setCodeFoldingEnabled(false);
        area.setAntiAliasingEnabled(true);
        area.setLineWrap(false);
        area.setHighlightCurrentLine(false);
        SyntaxStyleUtil.applyTheme(area);
        area.setFont(SyntaxStyleUtil.monoFont());  // after theme so settings font size is applied
        return area;
    }

    // ---- Editable-mode helpers -----------------------------------------------

    private static JTextField pathField() {
        JTextField f = new JTextField();
        f.putClientProperty("JTextField.placeholderText", "Drop a file here, or click Browse…");
        f.setEditable(false);   // path is set programmatically / via DnD / browse
        return f;
    }

    private static JPanel buildEditableHeader(JTextField pathField, JButton browseBtn,
                                              JComponent scroll) {
        JPanel row = new JPanel(new BorderLayout(4, 0));
        row.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));
        row.add(browseBtn,  BorderLayout.WEST);
        row.add(pathField,  BorderLayout.CENTER);
        JPanel panel = new JPanel(new BorderLayout());
        panel.add(row,   BorderLayout.NORTH);
        panel.add(scroll, BorderLayout.CENTER);
        return panel;
    }

    /** File-drop on a path field: sets field text and loads file into the paired editor. */
    private void setupDropOnField(JTextField field, RSyntaxTextArea targetEditor) {
        Border orig = field.getBorder();
        new DropTarget(field, DnDConstants.ACTION_COPY, new DropTargetAdapter() {
            @Override public void dragEnter(DropTargetDragEvent d) {
                if (d.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                    d.acceptDrag(DnDConstants.ACTION_COPY);
                    field.setBorder(BorderFactory.createLineBorder(new Color(0x4488FF), 2));
                } else { d.rejectDrag(); }
            }
            @Override public void dragExit(DropTargetEvent d) { field.setBorder(orig); }
            @Override @SuppressWarnings("unchecked")
            public void drop(DropTargetDropEvent d) {
                field.setBorder(orig);
                d.acceptDrop(DnDConstants.ACTION_COPY);
                try {
                    List<File> files = (List<File>)
                            d.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
                    if (!files.isEmpty() && files.get(0).isFile()) {
                        loadFileIntoEditor(files.get(0), field, targetEditor);
                        d.dropComplete(true); return;
                    }
                } catch (Exception ignored) {}
                d.dropComplete(false);
            }
        }, true);
    }

    /** File-drop directly on an editor pane (updates the paired path field too). */
    private void setupDropOnEditor(RSyntaxTextArea editor, JTextField pathField) {
        new DropTarget(editor, DnDConstants.ACTION_COPY, new DropTargetAdapter() {
            @Override public void dragEnter(DropTargetDragEvent d) {
                if (d.isDataFlavorSupported(DataFlavor.javaFileListFlavor))
                    d.acceptDrag(DnDConstants.ACTION_COPY);
                else d.rejectDrag();
            }
            @Override @SuppressWarnings("unchecked")
            public void drop(DropTargetDropEvent d) {
                d.acceptDrop(DnDConstants.ACTION_COPY);
                try {
                    List<File> files = (List<File>)
                            d.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
                    if (!files.isEmpty() && files.get(0).isFile()) {
                        loadFileIntoEditor(files.get(0), pathField, editor);
                        d.dropComplete(true); return;
                    }
                } catch (Exception ignored) {}
                d.dropComplete(false);
            }
        }, true);
    }

    private void browseAndLoad(JTextField pathField, RSyntaxTextArea editor) {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Select file to compare");
        if (!pathField.getText().isBlank()) {
            File cur = new File(pathField.getText().trim());
            fc.setCurrentDirectory(cur.isDirectory() ? cur : cur.getParentFile());
        }
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION)
            loadFileIntoEditor(fc.getSelectedFile(), pathField, editor);
    }

    private void loadFileIntoEditor(File f, JTextField pathField, RSyntaxTextArea editor) {
        if (CompareFilesDialog.looksLikeBinary(f)) {
            JOptionPane.showMessageDialog(this, f.getName() + " appears to be binary.",
                    "Binary file", JOptionPane.WARNING_MESSAGE);
            return;
        }
        SwingWorker<String, Void> worker = new SwingWorker<>() {
            @Override protected String doInBackground() throws Exception {
                return Files.readString(f.toPath());
            }
            @Override protected void done() {
                try {
                    String content = normalizeLF(get());
                    pathField.setText(f.getAbsolutePath());
                    loadingFile = true;
                    editor.setSyntaxEditingStyle(SyntaxStyleUtil.getSyntaxStyle(f.getName()));
                    editor.setText(content);
                    editor.setCaretPosition(0);
                    loadingFile = false;
                    if (debounce != null) debounce.stop();
                    computeAndDisplayDiff();
                } catch (Exception ex) {
                    loadingFile = false;
                    log.log(Level.WARNING, "Failed to load file for comparison", ex);
                    JOptionPane.showMessageDialog(DiffViewerWindow.this,
                            "Cannot read file: " + ex.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
                }
            }
        };
        worker.execute();
    }

    // ---- End editable-mode helpers -------------------------------------------

    private void syncScroll(JScrollPane left, JScrollPane right) {
        left.getVerticalScrollBar().addAdjustmentListener(e -> {
            if (!e.getValueIsAdjusting()) {
                right.getVerticalScrollBar().setValue(e.getValue());
            }
        });
        right.getVerticalScrollBar().addAdjustmentListener(e -> {
            if (!e.getValueIsAdjusting()) {
                left.getVerticalScrollBar().setValue(e.getValue());
            }
        });
        left.getHorizontalScrollBar().addAdjustmentListener(e -> {
            if (!e.getValueIsAdjusting()) {
                right.getHorizontalScrollBar().setValue(e.getValue());
            }
        });
        right.getHorizontalScrollBar().addAdjustmentListener(e -> {
            if (!e.getValueIsAdjusting()) {
                left.getHorizontalScrollBar().setValue(e.getValue());
            }
        });
    }

    private void selectRevision(JComboBox<RevisionItem> combo, String sha) {
        if (sha == null || combo == null) return;
        for (int i = 0; i < combo.getItemCount(); i++) {
            if (sha.equals(combo.getItemAt(i).revision.getRevisionFullName())) {
                combo.setSelectedIndex(i);
                return;
            }
        }
    }

    private void loadAndDiff() {
        if (oldCombo == null || newCombo == null) return;
        RevisionItem oldItem = (RevisionItem) oldCombo.getSelectedItem();
        RevisionItem newItem = (RevisionItem) newCombo.getSelectedItem();
        if (oldItem == null || newItem == null) return;

        SwingWorker<String[], Void> worker = new SwingWorker<>() {
            @Override
            protected String[] doInBackground() throws Exception {
                String oldContent = readFileFromCommit(oldItem.revision.getRevisionFullName());
                String newContent = readFileFromCommit(newItem.revision.getRevisionFullName());
                return new String[]{oldContent, newContent};
            }

            @Override
            protected void done() {
                try {
                    String[] texts = get();
                    oldText = texts[0];
                    newText = texts[1];
                    originalNewText = newText;
                    selectedEdits.clear();
                    computeAndDisplayDiff();
                    updateEditButtonsState();
                } catch (Exception e) {
                    log.log(Level.WARNING, "Failed to load files for diff", e);
                    oldPane.setText("Error: " + e.getMessage());
                }
            }
        };
        worker.execute();
    }

    private String readFileFromCommit(String sha) {
        try {
            String tempPath = Context.getGitRepoService().saveFile(sha, fileName);
            return Files.readString(Paths.get(tempPath));
        } catch (Exception e) {
            log.log(Level.WARNING, "Failed to read file from commit " + sha, e);
            return "";
        }
    }

    /** Normalise Windows (CRLF) and legacy Mac (CR) line endings to LF. */
    private static String normalizeLF(String text) {
        if (text == null) return null;
        return text.replace("\r\n", "\n").replace("\r", "\n");
    }

    private void computeAndDisplayDiff() {
        if (editableMode || inlineEditMode) {
            // In editable mode the panes ARE the source of truth
            oldText = oldPane.getText();
            newText = newPane.getText();
        }
        if (oldText == null || newText == null) return;

        // Normalise line endings so CRLF files diff and display correctly
        oldText = normalizeLF(oldText);
        newText = normalizeLF(newText);

        // Compute diff using JGit HISTOGRAM algorithm
        RawText oldRaw = new RawText(oldText.getBytes(StandardCharsets.UTF_8));
        RawText newRaw = new RawText(newText.getBytes(StandardCharsets.UTF_8));
        DiffAlgorithm algorithm = DiffAlgorithm.getAlgorithm(DiffAlgorithm.SupportedAlgorithm.HISTOGRAM);
        editList = algorithm.diff(RawTextComparator.WS_IGNORE_ALL, oldRaw, newRaw);

        // Feed the overview minimap
        overviewPanel.setData(editList, oldText.split("\n", -1), newText.split("\n", -1));
        SwingUtilities.invokeLater(this::updateOverviewViewport);

        if (!editableMode && !inlineEditMode) {
            // Non-editable: push the loaded text into the panes
            oldPane.setText(oldText);
            oldPane.setCaretPosition(0);
            newPane.setText(newText);
            newPane.setCaretPosition(0);
        }

        // Apply diff line highlights
        applyLineHighlights(oldPane, editList, true);
        applyLineHighlights(newPane, editList, false);

        // Re-apply selected edits highlight after regular highlights
        if (inlineEditMode) {
            applySelectedEditsHighlight();
        }

        // Update navigation
        currentDiff = -1;
        updateNavState();
        diffInfoLabel.setText(editList.size() + " difference" + (editList.size() != 1 ? "s" : ""));

        // Repaint center connector panel
        centerPanel.repaint();

        // Auto-scroll to first diff
        if (!editList.isEmpty()) {
            currentDiff = 0;
            scrollToCurrentDiff();
            updateNavState();
        }
    }

    private void applyLineHighlights(RSyntaxTextArea pane, EditList edits, boolean isOld) {
        pane.removeAllLineHighlights();

        for (Edit edit : edits) {
            int beginLine, endLine;
            Color color;

            if (isOld) {
                beginLine = edit.getBeginA();
                endLine = edit.getEndA();
                color = switch (edit.getType()) {
                    case DELETE -> SyntaxStyleUtil.deletedBg();
                    case REPLACE -> SyntaxStyleUtil.changedBg();
                    default -> null;
                };
            } else {
                beginLine = edit.getBeginB();
                endLine = edit.getEndB();
                color = switch (edit.getType()) {
                    case INSERT -> SyntaxStyleUtil.addedBg();
                    case REPLACE -> SyntaxStyleUtil.changedBg();
                    default -> null;
                };
            }

            if (color != null) {
                for (int line = beginLine; line < endLine; line++) {
                    try {
                        pane.addLineHighlight(line, color);
                    } catch (Exception e) {
                        log.log(Level.FINE, "Failed to highlight line " + line, e);
                    }
                }
            }
        }
    }

    private void navigateDiff(int direction) {
        if (editList == null || editList.isEmpty()) return;
        currentDiff += direction;
        currentDiff = Math.max(0, Math.min(currentDiff, editList.size() - 1));
        scrollToCurrentDiff();
        updateNavState();
    }

    private void scrollToCurrentDiff() {
        if (editList == null || currentDiff < 0 || currentDiff >= editList.size()) return;

        Edit edit = editList.get(currentDiff);
        scrollToLine(oldPane, edit.getBeginA());
        scrollToLine(newPane, edit.getBeginB());
    }

    private void scrollToLine(RSyntaxTextArea pane, int lineNumber) {
        try {
            if (lineNumber >= pane.getLineCount()) return;
            int charOffset = pane.getLineStartOffset(lineNumber);
            pane.setCaretPosition(charOffset);

            Rectangle lineRect = pane.modelToView(charOffset);
            if (lineRect == null) return;

            // Directly position the scroll bar so the target line sits 1/4 of the
            // viewport height from the top.  scrollRectToVisible() is unreliable here
            // because Swing only scrolls the *minimum* amount — a line that is already
            // partially visible (at the bottom of the viewport) will not be moved to
            // the top, causing the "line shown at bottom" symptom.
            RTextScrollPane scroll = (pane == oldPane) ? leftScroll : rightScroll;
            JScrollBar bar = scroll.getVerticalScrollBar();
            int margin = Math.max(40, scroll.getViewport().getHeight() / 4);
            int target = Math.max(0, lineRect.y - margin);
            target = Math.min(target, bar.getMaximum() - bar.getModel().getExtent());
            bar.setValue(target);
        } catch (Exception e) {
            log.log(Level.FINE, "Failed to scroll to line", e);
        }
    }

    private void updateNavState() {
        if (editList == null || editList.isEmpty()) {
            prevBtn.setEnabled(false);
            nextBtn.setEnabled(false);
            diffInfoLabel.setText("No differences");
        } else {
            prevBtn.setEnabled(currentDiff > 0);
            nextBtn.setEnabled(currentDiff < editList.size() - 1);
            diffInfoLabel.setText("Diff " + (currentDiff + 1) + " / " + editList.size());
        }
    }

    /**
     * Custom panel that draws colored trapezoid connectors between
     * corresponding diff regions in the left and right editors.
     */
    private class DiffConnectorPanel extends JPanel {

        DiffConnectorPanel() {
            setOpaque(true);
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            if (editList == null || editList.isEmpty()) return;

            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            int w = getWidth();

            // Compute Y offset of each viewport relative to this panel
            int leftOffsetY = getViewportOffsetY(leftScroll);
            int rightOffsetY = getViewportOffsetY(rightScroll);
            int leftScrollPos = leftScroll.getViewport().getViewPosition().y;
            int rightScrollPos = rightScroll.getViewport().getViewPosition().y;

            int panelHeight = getHeight();

            for (Edit edit : editList) {
                Color color = getConnectorColor(edit);
                if (color == null) continue;

                int leftTop    = getLineYInEditor(oldPane, edit.getBeginA()) - leftScrollPos  + leftOffsetY;
                int leftBottom = getLineYInEditor(oldPane, edit.getEndA())   - leftScrollPos  + leftOffsetY;
                int rightTop   = getLineYInEditor(newPane, edit.getBeginB()) - rightScrollPos + rightOffsetY;
                int rightBottom= getLineYInEditor(newPane, edit.getEndB())   - rightScrollPos + rightOffsetY;

                if (leftBottom < 0 && rightBottom < 0) continue;
                if (leftTop > panelHeight && rightTop > panelHeight) continue;

                if (leftTop  == leftBottom)  leftBottom  = leftTop  + 2;
                if (rightTop == rightBottom) rightBottom = rightTop + 2;

                float cx1 = w * 0.4f;
                float cx2 = w * 0.6f;

                java.awt.geom.GeneralPath path = new java.awt.geom.GeneralPath();
                path.moveTo(0, leftTop);
                path.curveTo(cx1, leftTop,    cx2, rightTop,    w, rightTop);
                path.lineTo(w, rightBottom);
                path.curveTo(cx2, rightBottom, cx1, leftBottom, 0, leftBottom);
                path.closePath();

                g2.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), 240));
                g2.fill(path);

                /*
                //The frame
                                g2.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), 180));
                g2.setStroke(new BasicStroke(1f));
                g2.draw(new java.awt.geom.CubicCurve2D.Float(
                       0, leftTop,    cx1, leftTop,    cx2, rightTop,    w, rightTop));
                g2.draw(new java.awt.geom.CubicCurve2D.Float(
                        0, leftBottom, cx1, leftBottom, cx2, rightBottom, w, rightBottom));
                */

            }

            g2.dispose();
        }

        private Color getConnectorColor(Edit edit) {
            return switch (edit.getType()) {
                case DELETE  -> SyntaxStyleUtil.deletedBg();
                case INSERT  -> SyntaxStyleUtil.addedBg();
                case REPLACE -> SyntaxStyleUtil.changedBg();
                default      -> null;
            };
        }

        private int getLineYInEditor(RSyntaxTextArea pane, int lineNumber) {
            try {
                int lineCount = pane.getLineCount();
                if (lineNumber >= lineCount) lineNumber = lineCount - 1;
                if (lineNumber < 0) lineNumber = 0;
                int offset = pane.getLineStartOffset(lineNumber);
                Rectangle rect = pane.modelToView(offset);
                if (rect != null) return rect.y;
            } catch (Exception ignored) {
            }
            return 0;
        }

        private int getViewportOffsetY(RTextScrollPane scrollPane) {
            try {
                Point p = SwingUtilities.convertPoint(scrollPane.getViewport(), 0, 0, this);
                return p.y;
            } catch (Exception e) {
                return 0;
            }
        }
    }

    // ---- Inline edit mode methods ------------------------------------------

    private void setupInlineEditListeners() {
        javax.swing.event.DocumentListener editListener = new javax.swing.event.DocumentListener() {
            private void trigger() {
                if (inlineEditMode && !loadingFile) {
                    editDebounce.restart();
                }
            }
            public void insertUpdate(javax.swing.event.DocumentEvent e)  { trigger(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e)  { trigger(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { trigger(); }
        };
        newPane.getDocument().addDocumentListener(editListener);

        newPane.addCaretListener(e -> {
            if (inlineEditMode && editList != null && !editList.isEmpty()) {
                try {
                    int caretLine = newPane.getLineOfOffset(e.getDot());
                    for (int i = 0; i < editList.size(); i++) {
                        Edit edit = editList.get(i);
                        if (caretLine >= edit.getBeginB() && caretLine < edit.getEndB()) {
                            currentDiff = i;
                            updateNavState();
                            break;
                        }
                    }
                } catch (Exception ignored) {}
            }
        });

        newPane.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.isControlDown() && e.getClickCount() == 1 && inlineEditMode) {
                    try {
                        int line = newPane.getLineOfOffset(newPane.viewToModel2D(e.getPoint()));
                        toggleEditSelection(line);
                    } catch (Exception ignored) {}
                }
            }
        });
    }

    private void toggleInlineEditMode() {
        inlineEditMode = !inlineEditMode;

        if (inlineEditMode) {
            if (originalNewText == null) {
                originalNewText = newText;
            }
            newPane.setEditable(true);
            newPane.setHighlightCurrentLine(true);
            editToggleBtn.setText("Editing");
            editToggleBtn.putClientProperty("JButton.buttonType", "square");
            editToggleBtn.setBackground(SyntaxStyleUtil.changedBg());
        } else {
            newPane.setEditable(false);
            newPane.setHighlightCurrentLine(false);
            editToggleBtn.setText("Edit");
            editToggleBtn.putClientProperty("JButton.buttonType", null);
            editToggleBtn.setBackground(null);
        }

        updateEditButtonsState();
    }

    private void updateEditButtonsState() {
        boolean hasChanges = !newPane.getText().equals(originalNewText != null ? originalNewText : "");
        boolean hasEdits = editList != null && !editList.isEmpty();
        boolean hasSelected = !selectedEdits.isEmpty();

        saveBtn.setEnabled(inlineEditMode && hasChanges);
        stageBtn.setEnabled(inlineEditMode && hasEdits);
        stageSelectedBtn.setEnabled(inlineEditMode && hasSelected);
        revertBtn.setEnabled(inlineEditMode && hasChanges);
    }

    private void toggleEditSelection(int lineNumber) {
        if (editList == null) return;

        for (int i = 0; i < editList.size(); i++) {
            Edit edit = editList.get(i);
            if (lineNumber >= edit.getBeginB() && lineNumber < edit.getEndB()) {
                if (selectedEdits.get(i)) {
                    selectedEdits.clear(i);
                } else {
                    selectedEdits.set(i);
                }
                applySelectedEditsHighlight();
                updateEditButtonsState();
                break;
            }
        }
    }

    private void applySelectedEditsHighlight() {
        if (editList == null) return;

        for (int i = 0; i < editList.size(); i++) {
            Edit edit = editList.get(i);
            if (selectedEdits.get(i)) {
                for (int line = edit.getBeginB(); line < edit.getEndB(); line++) {
                    try {
                        newPane.addLineHighlight(line, new Color(255, 215, 0, 100));
                    } catch (Exception ignored) {}
                }
            }
        }
    }

    private void saveChangesToDisk() {
        if (fileName == null || fileName.isEmpty()) {
            JOptionPane.showMessageDialog(this, "No file associated with this diff",
                    "Error", JOptionPane.ERROR_MESSAGE);
            return;
        }

        try {
            String content = newPane.getText();
            File file = new File(Context.getGitRepoService().getGitDir().getParentFile(), fileName);
            Files.writeString(file.toPath(), content);
            originalNewText = content;
            JOptionPane.showMessageDialog(this, "File saved successfully:\n" + file.getAbsolutePath(),
                    "Saved", JOptionPane.INFORMATION_MESSAGE);
            updateEditButtonsState();

            if (Context.getMainFrame() != null) {
                Context.getMainFrame().refreshStatus();
            }
        } catch (Exception e) {
            log.log(Level.WARNING, "Failed to save file", e);
            JOptionPane.showMessageDialog(this, "Failed to save file: " + e.getMessage(),
                    "Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void stageAllChanges() {
        try {
            stageChanges(null);
            JOptionPane.showMessageDialog(this, "All changes staged successfully",
                    "Staged", JOptionPane.INFORMATION_MESSAGE);
        } catch (Exception e) {
            log.log(Level.WARNING, "Failed to stage changes", e);
            JOptionPane.showMessageDialog(this, "Failed to stage changes: " + e.getMessage(),
                    "Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void stageSelectedChanges() {
        if (selectedEdits.isEmpty()) {
            JOptionPane.showMessageDialog(this, "No changes selected\nCtrl+Click on a diff to select it",
                    "Info", JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        try {
            List<Integer> selectedIndices = new ArrayList<>();
            for (int i = selectedEdits.nextSetBit(0); i >= 0; i = selectedEdits.nextSetBit(i + 1)) {
                selectedIndices.add(i);
            }
            stageChanges(selectedIndices);
            selectedEdits.clear();
            applyLineHighlights(newPane, editList, false);
            JOptionPane.showMessageDialog(this, "Selected changes staged successfully",
                    "Staged", JOptionPane.INFORMATION_MESSAGE);
        } catch (Exception e) {
            log.log(Level.WARNING, "Failed to stage selected changes", e);
            JOptionPane.showMessageDialog(this, "Failed to stage changes: " + e.getMessage(),
                    "Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void stageChanges(List<Integer> editIndices) throws Exception {
        if (fileName == null || fileName.isEmpty()) {
            throw new Exception("No file associated with this diff");
        }

        Repository repo = Context.getGitRepoService().getRepository();
        if (repo == null) {
            throw new Exception("Not in a git repository");
        }

        String contentToStage;
        if (editIndices == null) {
            contentToStage = newPane.getText();
        } else {
            contentToStage = buildContentFromSelectedEdits(editIndices);
        }

        try (Git git = new Git(repo)) {
            ByteArrayInputStream is = new ByteArrayInputStream(contentToStage.getBytes(StandardCharsets.UTF_8));
            AddCommand addCommand = git.add();
            addCommand.addFilepattern(fileName);
            addCommand.call();

            repo.getObjectDatabase().newInserter();
        }

        if (Context.getMainFrame() != null) {
            Context.getMainFrame().refreshStatus();
        }
        updateEditButtonsState();
    }

    private String buildContentFromSelectedEdits(List<Integer> editIndices) {
        if (oldText == null || editList == null) {
            return newPane.getText();
        }

        String[] oldLines = oldText.split("\n", -1);
        String[] newLines = newPane.getText().split("\n", -1);
        StringBuilder result = new StringBuilder();
        int oldLinePtr = 0;

        for (int editIdx = 0; editIdx < editList.size(); editIdx++) {
            Edit edit = editList.get(editIdx);

            while (oldLinePtr < edit.getBeginA()) {
                result.append(oldLines[oldLinePtr]).append('\n');
                oldLinePtr++;
            }

            if (editIndices.contains(editIdx)) {
                for (int i = edit.getBeginB(); i < edit.getEndB(); i++) {
                    result.append(newLines[i]).append('\n');
                }
            } else {
                for (int i = edit.getBeginA(); i < edit.getEndA(); i++) {
                    result.append(oldLines[i]).append('\n');
                }
            }
            oldLinePtr = edit.getEndA();
        }

        while (oldLinePtr < oldLines.length - 1) {
            result.append(oldLines[oldLinePtr]).append('\n');
            oldLinePtr++;
        }
        if (oldLinePtr < oldLines.length) {
            result.append(oldLines[oldLinePtr]);
        }

        if (result.length() > 0 && result.charAt(result.length() - 1) == '\n'
                && oldText.endsWith("\n")) {
        } else if (result.length() > 0 && result.charAt(result.length() - 1) == '\n'
                && !oldText.endsWith("\n")) {
            result.setLength(result.length() - 1);
        }

        return result.toString();
    }

    private void revertAllChanges() {
        if (originalNewText == null) return;

        int choice = JOptionPane.showConfirmDialog(this,
                "Revert all changes? This cannot be undone.",
                "Confirm Revert",
                JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE);

        if (choice == JOptionPane.YES_OPTION) {
            loadingFile = true;
            newPane.setText(originalNewText);
            newPane.setCaretPosition(0);
            loadingFile = false;
            selectedEdits.clear();
            computeAndDisplayDiff();
            updateEditButtonsState();
        }
    }

    // ---- End inline edit mode methods --------------------------------------

    // Revision combo item
    private static class RevisionItem {
        final ScmRevisionInformation revision;

        RevisionItem(ScmRevisionInformation revision) {
            this.revision = revision;
        }

        @Override
        public String toString() {
            String sha = revision.getRevisionFullName();
            String shortSha = sha != null && sha.length() > 8 ? sha.substring(0, 8) : (sha != null ? sha : "");
            String msg = revision.getShortMessage();
            if (msg != null && msg.length() > 50) msg = msg.substring(0, 50) + "...";
            String date = revision.getDate() != null ? GitemberUtil.formatDate(revision.getDate()) : "";
            return shortSha + " " + date + " " + (msg != null ? msg : "");
        }
    }
}
