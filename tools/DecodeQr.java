import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.BufferedWriter;
import java.net.Socket;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public final class DecodeQr {
    public static void main(String[] args) throws Exception {
        BufferedImage image = ImageIO.read(new File(args[0]));
        String value = decode(image);
        if (args.length == 4 && (args[1].equals("check-stats") || args[1].equals("check-stats-v2"))) {
            Map<String, String> query = query(value);
            String invitation = query.get("invitationID");
            String body;
            if (args[1].equals("check-stats-v2")) {
                long timestamp = System.currentTimeMillis() / 1000L;
                byte[] nonceBytes = new byte[18];
                new SecureRandom().nextBytes(nonceBytes);
                String nonce = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(nonceBytes);
                String signed = "shadowlink-guest-v2\nstats\n" + invitation.toLowerCase()
                        + "\n" + timestamp + "\n" + nonce;
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(query.get("statsToken").getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
                StringBuilder proof = new StringBuilder();
                for (byte b : mac.doFinal(signed.getBytes(StandardCharsets.UTF_8))) {
                    proof.append(String.format("%02x", b));
                }
                body = "{\"protocol\":2,\"operation\":\"stats\",\"invitationID\":\"" + invitation
                        + "\",\"timestamp\":" + timestamp + ",\"nonce\":\"" + nonce
                        + "\",\"proof\":\"" + proof + "\"}";
            } else {
                body = "{\"invitationID\":\"" + invitation
                        + "\",\"statsToken\":\"" + query.get("statsToken") + "\"}";
            }
            try (Socket socket = new Socket(args[2], Integer.parseInt(args[3]));
                 BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
                 BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))) {
                writer.write(body);
                writer.newLine();
                writer.flush();
                String reply = reader.readLine();
                System.out.println("Stats protocol: ok=" + reply.contains("\"ok\":true")
                        + ", unauthorized=" + reply.contains("unauthorized")
                        + ", unavailable=" + reply.contains("unavailable"));
            }
            return;
        }
        if (args.length == 1) {
            System.out.println("QR decoded: " + value.startsWith("qwdtt://config") + ", characters=" + value.length());
            return;
        }
        Process process = new ProcessBuilder(
                args[1], "-s", args[2], "shell", "am", "start",
                "-a", "android.intent.action.VIEW", "-d", shellQuote(value),
                "-n", "net.shadowlink.client/com.wdtt.client.MainActivity"
        ).redirectErrorStream(true).start();
        if (process.waitFor() != 0) {
            throw new IllegalStateException("adb could not deliver the QR invitation");
        }
        System.out.println("QR invitation delivered to Shadow Link");
    }

    private static String shellQuote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private static Map<String, String> query(String value) throws Exception {
        Map<String, String> values = new HashMap<>();
        String raw = new URI(value).getRawQuery();
        for (String pair : raw.split("&")) {
            int equals = pair.indexOf('=');
            if (equals > 0) {
                values.put(URLDecoder.decode(pair.substring(0, equals), "UTF-8"),
                        URLDecoder.decode(pair.substring(equals + 1), "UTF-8"));
            }
        }
        return values;
    }

    private static String decode(BufferedImage image) throws Exception {
        List<BufferedImage> attempts = new ArrayList<>();
        attempts.add(image);
        int width = image.getWidth();
        int height = image.getHeight();
        int left = (int) (width * 0.18);
        int top = (int) (height * 0.23);
        int cropWidth = (int) (width * 0.64);
        int cropHeight = (int) (height * 0.34);
        attempts.add(image.getSubimage(left, top, cropWidth, cropHeight));
        Exception last = null;
        for (BufferedImage candidate : attempts) {
            try {
                return decodeCandidate(candidate);
            } catch (Exception error) {
                last = error;
            }
        }
        throw last;
    }

    private static String decodeCandidate(BufferedImage image) throws Exception {
        int width = image.getWidth();
        int height = image.getHeight();
        int[] pixels = image.getRGB(0, 0, width, height, null, 0, width);
        BinaryBitmap bitmap = new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(width, height, pixels)));
        return new MultiFormatReader().decode(bitmap).getText();
    }
}
