import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

// Invoked only by the isolated pilot script. No Spring context or HTTP endpoint.
class PilotPasswordHash {
    public static void main(String[] args) throws Exception {
        var reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        var encoder = new BCryptPasswordEncoder();
        for (int i = 0; i < 2; i++) {
            String password = reader.readLine();
            if (password == null || !password.matches("[!-~]{16,72}")) {
                throw new IllegalArgumentException("invalid_pilot_password");
            }
            System.out.println(encoder.encode(password));
        }
    }
}
