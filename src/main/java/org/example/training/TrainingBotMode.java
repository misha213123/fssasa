package org.example.training;

import com.github.kwhat.jnativehook.GlobalScreen;
import com.github.kwhat.jnativehook.NativeHookException;
import com.github.kwhat.jnativehook.dispatcher.SwingDispatchService;
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent;
import com.github.kwhat.jnativehook.keyboard.NativeKeyListener;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.event.InputEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.prefs.Preferences;

/**
 * Separate opt-in shooting-range mode. It is not connected to the existing
 * continuous macros. It only recognizes the English Training Mode header
 * and the [BOT] label from the supplied 16:9 training screenshot.
 */
public final class TrainingBotMode implements NativeKeyListener {
    private static final int WIDTH = 1600, HEIGHT = 900;
    private static final int STEP_MS = 5, MAX_DELAY_MS = 500;
    private static final long CLEAR_NS = TimeUnit.MILLISECONDS.toNanos(120);
    private static final String[] HEADER = {
        "...............................................................................................................",
        "...............................................................................................................",
        "..#..#...................#..................................................................#..................",
        ".########................#.............#.........................###....###.................##.................",
        "....###..........................................................###....###.................##.................",
        "....##........#...##.....#.......#.............#......#####......###...####....###......######....##...........",
        "....##....#####.######...##..#######...#...#######...#######.....####..####....######...#######...#####.........",
        "....##....###......###...##..###..##...#...###..##..###.##.......####.#####..##...##...##..###..##...##........",
        "....##....##......####...##..##...##...##..##...##..##.##.......####.#####..##....##..##....##..##...##........",
        "....##....##.....#####...##..##...##...##..##...##..##.##.......##.#######..##....##.##....##..#######.........",
        "....##....##....###.##...##..##...##...##..##...##...#####.......##.###.###..##....##.##....##..##.............",
        "....##....##....##..##...##..##...##...##..##...##...####........##..##..##..##...##..###..###..##.............",
        "....##....##....######...##..##...##...##..##...##..###..........##..##..##..###.###...#######..###.##.........",
        "....##.....#....######...##..##...##...##..##...##...######......##......##...#####.....######...#####.........",
        "....................................................###..###...................................................",
        "....................................................##...###...................................................",
        "....................................................#######...................................................."
    };
    private static final String[] BOT = {
        ".............................................",
        ".............................................",
        ".............................................",
        "...###...................................##..",
        "...##.....####......#####....#.######........",
        "...##....##..##....##...##......##...........",
        "...##....##..##...##.....##.....##.......##..",
        "...##....##..##...##.....##.....##.......##..",
        "...##....######...##.....##.....##.......##..",
        "...##....##...##..##.....##.....##.......##..",
        "...##....##...##..##.....##.....##.......##..",
        "...##....##...##...##...##......##.......##..",
        "...##....######.........#.......##.......##..",
        "...##....................................##..",
        "...###...................................##..",
        ".............................................",
        "............................................."
    };

    private final JFrame frame = new JFrame("CrossFireMacro RU - тренировочный режим");
    private final JLabel status = new JLabel("Выключено");
    private final JLabel counter = new JLabel("Обнаружений: 0");
    private final JCheckBox testOnly = new JCheckBox("Проверка без клика", true);
    private final JButton toggle = new JButton("Включить (F8)");
    private final Preferences preferences = Preferences.userNodeForPackage(TrainingBotMode.class);
    private final JSpinner delaySpinner;
    private final Robot robot;
    private final ScheduledExecutorService scanner = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "training-screen-scan");
        t.setDaemon(true);
        return t;
    });

    private volatile boolean armed;
    private volatile boolean dryRun = true;
    private volatile boolean closing;
    private volatile int delayMs;
    private volatile long generation;
    private long observedGeneration = -1;
    private long firstSeen = -1;
    private long absentSince = -1;
    private int consecutive;
    private boolean latched;
    private long detections;
    private String previousStatus;

    private TrainingBotMode() throws AWTException {
        delayMs = Math.max(0, Math.min(MAX_DELAY_MS, preferences.getInt("delayMs", 100)));
        delaySpinner = new JSpinner(new SpinnerNumberModel(delayMs, 0, MAX_DELAY_MS, STEP_MS));
        robot = new Robot();
        robot.setAutoDelay(0);
    }

    private void open() throws NativeHookException {
        JPanel panel = new JPanel();
        panel.setBorder(BorderFactory.createEmptyBorder(15, 16, 15, 16));
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("Тренировочный режим: [BOT]");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 16f));
        panel.add(title);
        panel.add(Box.createVerticalStrut(10));
        panel.add(status);
        panel.add(counter);
        panel.add(Box.createVerticalStrut(10));

        JPanel delayRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        delayRow.add(new JLabel("Задержка, мс: "));
        delayRow.add(delaySpinner);
        delaySpinner.addChangeListener(e -> {
            delayMs = ((Number) delaySpinner.getValue()).intValue();
            preferences.putInt("delayMs", delayMs);
            System.out.println("Задержка: " + delayMs + " мс");
        });
        panel.add(delayRow);
        testOnly.addActionListener(e -> {
            dryRun = testOnly.isSelected();
            setArmed(false);
        });
        panel.add(testOnly);
        panel.add(Box.createVerticalStrut(8));
        toggle.addActionListener(e -> setArmed(!armed));
        panel.add(toggle);
        panel.add(Box.createVerticalStrut(8));
        panel.add(new JLabel("F8 - включить/выключить; Esc - остановить"));
        panel.add(new JLabel("Num + / Num - : шаг 5 мс"));
        panel.add(new JLabel("Только Training Mode, метки [BOT], экран 16:9."));
        panel.add(new JLabel("При потере метки ожидающий клик отменяется."));

        frame.setContentPane(panel);
        frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override public void windowClosed(WindowEvent e) { close(); }
        });
        frame.pack();
        frame.setLocationByPlatform(true);
        GlobalScreen.setEventDispatcher(new SwingDispatchService());
        GlobalScreen.registerNativeHook();
        GlobalScreen.addNativeKeyListener(this);
        frame.setVisible(true);
        scanner.scheduleWithFixedDelay(this::scan, 0, 30, TimeUnit.MILLISECONDS);
    }

    private void setArmed(boolean value) {
        if (closing) return;
        armed = value;
        generation++;
        toggle.setText(value ? "Выключить (F8)" : "Включить (F8)");
        status.setText(value ? "Ожидание тренировочного экрана" : "Выключено");
    }

    private void close() {
        closing = true;
        armed = false;
        generation++;
        scanner.shutdownNow();
        GlobalScreen.removeNativeKeyListener(this);
        try {
            GlobalScreen.unregisterNativeHook();
        } catch (NativeHookException e) {
            System.err.println(e.getMessage());
        }
    }

    private void adjust(int amount) {
        int value = Math.max(0, Math.min(MAX_DELAY_MS, delayMs + amount));
        delaySpinner.setValue(value);
    }

    @Override public void nativeKeyPressed(NativeKeyEvent e) {
        if (closing) return;
        if (e.getKeyCode() == NativeKeyEvent.VC_ESCAPE) {
            if (armed) setArmed(false);
            return;
        }
        // Windows virtual-key codes for the numeric keypad's + and -.
        int raw = e.getRawCode();
        if (raw == 0x6B) adjust(STEP_MS);
        else if (raw == 0x6D) adjust(-STEP_MS);
    }

    @Override public void nativeKeyReleased(NativeKeyEvent e) {
        if (!closing && e.getKeyCode() == NativeKeyEvent.VC_F8) setArmed(!armed);
    }

    @Override public void nativeKeyTyped(NativeKeyEvent e) { }

    private void resetDetection() {
        firstSeen = -1;
        absentSince = -1;
        consecutive = 0;
        latched = false;
    }

    private void showStatus(String text) {
        if (text.equals(previousStatus)) return;
        previousStatus = text;
        final long revision = generation;
        SwingUtilities.invokeLater(() -> {
            if (!closing && generation == revision) status.setText(text);
        });
    }

    private void scan() {
        try {
            final long revision = generation;
            if (observedGeneration != revision) {
                observedGeneration = revision;
                resetDetection();
                previousStatus = null;
            }
            if (!armed || closing) return;
            if (frame.isActive()) {
                resetDetection();
                showStatus("Ожидание: окно тренировки должно быть на экране");
                return;
            }
            Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();
            if (Math.abs(screen.width / (double) screen.height - 16.0 / 9.0) > 0.035) {
                resetDetection();
                showStatus("Ожидание: требуется экран 16:9");
                return;
            }
            BufferedImage image = normalize(robot.createScreenCapture(new Rectangle(screen)));
            int[] pixels = image.getRGB(0, 0, WIDTH, HEIGHT, null, 0, WIDTH);
            if (!hasHeader(pixels)) {
                resetDetection();
                showStatus("Ожидание: Training Mode не найден");
                return;
            }
            boolean visible = hasBot(pixels);
            long now = System.nanoTime();
            if (!visible) {
                firstSeen = -1;
                consecutive = 0;
                if (absentSince < 0) absentSince = now;
                if (now - absentSince >= CLEAR_NS) latched = false;
                showStatus("Ожидание метки [BOT]");
                return;
            }
            absentSince = -1;
            if (latched) {
                showStatus("Метка обработана; ожидание исчезновения");
                return;
            }
            if (firstSeen < 0) firstSeen = now;
            consecutive++;
            showStatus("Метка [BOT] найдена; задержка " + delayMs + " мс");
            if (consecutive < 2 || now - firstSeen < TimeUnit.MILLISECONDS.toNanos(delayMs)) return;
            if (!armed || closing || generation != revision || frame.isActive()) return;
            latched = true;
            if (!dryRun) {
                try {
                    robot.mousePress(InputEvent.BUTTON1_DOWN_MASK);
                    robot.delay(25);
                } finally {
                    robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
                }
            }
            final long count = ++detections;
            final boolean test = dryRun;
            SwingUtilities.invokeLater(() -> {
                if (!closing) counter.setText("Обнаружений: " + count);
            });
            System.out.println((test ? "Тест: метка" : "Клик: метка") + " [BOT], задержка " + delayMs + " мс");
        } catch (RuntimeException e) {
            resetDetection();
            showStatus("Захват экрана недоступен: " + e.getClass().getSimpleName());
        }
    }

    private static BufferedImage normalize(BufferedImage input) {
        if (input.getWidth() == WIDTH && input.getHeight() == HEIGHT) return input;
        BufferedImage result = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = result.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(input, 0, 0, WIDTH, HEIGHT, null);
        } finally {
            g.dispose();
        }
        return result;
    }

    private static boolean white(int color) {
        int r = (color >> 16) & 255, g = (color >> 8) & 255, b = color & 255;
        int min = Math.min(r, Math.min(g, b)), max = Math.max(r, Math.max(g, b));
        return min > 160 && max - min < 60;
    }

    private static boolean orange(int color) {
        int r = (color >> 16) & 255, g = (color >> 8) & 255, b = color & 255;
        return r > 110 && r * 10 > g * 13 && g * 10 > b * 11;
    }

    private static boolean match(int[] pixels, int x, int y, String[] template, boolean useWhite, int threshold) {
        int both = 0, either = 0;
        for (int row = 0; row < template.length; row++) {
            String line = template[row];
            int pos = (y + row) * WIDTH + x;
            for (int col = 0; col < line.length(); col++) {
                boolean wanted = line.charAt(col) == '#';
                boolean actual = useWhite ? white(pixels[pos + col]) : orange(pixels[pos + col]);
                if (wanted && actual) both++;
                if (wanted || actual) either++;
            }
        }
        return either > 0 && both * 100 >= threshold * either;
    }

    private static boolean hasHeader(int[] pixels) {
        for (int y = 2; y <= 13; y++) {
            for (int x = 766; x <= 786; x++) {
                if (match(pixels, x, y, HEADER, true, 70)) return true;
            }
        }
        return false;
    }

    private static boolean hasBot(int[] pixels) {
        // Only a narrow central region below the crosshair, not the kill feed.
        for (int y = 420; y <= 690; y++) {
            for (int x = 650; x <= 810; x++) {
                if (!orange(pixels[(y + 7) * WIDTH + x + 3])) continue;
                if (!orange(pixels[(y + 8) * WIDTH + x + 11])) continue;
                if (match(pixels, x, y, BOT, false, 67)) return true;
            }
        }
        return false;
    }

    public static void main(String[] args) throws Exception {
        // Offline image-only diagnostic; does not initialize mouse or keyboard hooks.
        if (args.length == 2 && "--check".equals(args[0])) {
            BufferedImage input = ImageIO.read(new File(args[1]));
            if (input == null) throw new IllegalArgumentException("PNG or JPEG image required");
            BufferedImage image = normalize(input);
            int[] pixels = image.getRGB(0, 0, WIDTH, HEIGHT, null, 0, WIDTH);
            System.out.println("Training Mode: " + hasHeader(pixels));
            System.out.println("[BOT]: " + hasBot(pixels));
            return;
        }
        SwingUtilities.invokeLater(() -> {
            try {
                new TrainingBotMode().open();
            } catch (Exception e) {
                e.printStackTrace();
                JOptionPane.showMessageDialog(null, e.toString(), "Ошибка запуска", JOptionPane.ERROR_MESSAGE);
            }
        });
    }
}
