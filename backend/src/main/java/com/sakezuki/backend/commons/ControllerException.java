package com.sakezuki.backend.commons;

import com.sakezuki.backend.credit.CreditApprovalChanged;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.converter.HttpMessageNotReadableException;

@Slf4j
@RestControllerAdvice
public class ControllerException {
    @ExceptionHandler(CreditApprovalChanged.class)
    public ResponseEntity<?> creditApprovalChanged(CreditApprovalChanged e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).cacheControl(org.springframework.http.CacheControl.noStore())
                .body(java.util.Map.of("code", "CREDIT_APPROVAL_CHANGED", "message", e.getMessage(), "credits", e.getCredits()));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<String> status(ResponseStatusException e) {
        return ResponseEntity.status(e.getStatusCode()).headers(e.getHeaders())
                .cacheControl(org.springframework.http.CacheControl.noStore()).body(e.getReason());
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<String> conflict(DataIntegrityViolationException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body("이미 사용 중인 회원 정보입니다. 기존 계정으로 로그인하거나 정보를 확인해 주세요.");
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<String> authentication(AuthenticationException e) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("로그인 정보를 확인하거나 다시 로그인해 주세요.");
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<String> forbidden(AccessDeniedException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body("접근 권한이 없습니다.");
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<String> unreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().body("요청 형식을 확인해 주세요.");
    }
    @ExceptionHandler(org.springframework.web.HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<String> unsupportedMedia() {
        return ResponseEntity.status(415).body("지원하지 않는 미디어 유형입니다.");
    }

    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    public ResponseEntity<String> oversizedMultipart() {
        return ResponseEntity.status(413).body("업로드 용량을 줄여 주세요.");
    }

    @ExceptionHandler({org.springframework.web.multipart.support.MissingServletRequestPartException.class,
            org.springframework.web.multipart.MultipartException.class})
    public ResponseEntity<String> malformedParameter() {
        return ResponseEntity.status(422).body("필수 입력과 요청 형식을 확인해 주세요.");
    }
    // 입력 오류와 예기치 않은 서버 오류를 구분해 프론트가 실패 상태를 표시할 수 있게 한다.
    // 내부 예외 상세는 로그에 남기고 일반 오류 응답에는 노출하지 않는다.
    // 400
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<String> illegalArgumentException(IllegalArgumentException e){
        log.warn("잘못된 요청: 입력값 확인 필요");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(e.getMessage());
    }
    // 401
    @ExceptionHandler(BadCredentialsException.class)
    public ResponseEntity<String> badCredentialsException(BadCredentialsException e){
        log.warn("로그인 실패: 자격증명 확인 필요");
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("아이디나 비밀번호가 잘못되었습니다.");
    }
    // 404
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<String> noResourceFoundException(NoResourceFoundException e){
        log.warn("요청한 페이지를 찾을 수 없습니다.");
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body("요청한 페이지를 찾을 수 없습니다.");
    }
    // 405
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<String> httpRequestMethodNotSupportedException(HttpRequestMethodNotSupportedException e){
        log.warn("지원하지 않는 HTTP 메서드입니다: {}",e.getMessage());
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).body("잘못된 요청입니다.");
    }
    // 500
    @ExceptionHandler(Exception.class)
    public ResponseEntity<String> exception(Exception e){
        // 외부 사업자·SQL 예외에는 요청 본문이나 식별정보가 포함될 수 있어 클래스명만 기록한다.
        log.error("요청 처리 실패: {}",e.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body("알 수 없는 오류가 발생했습니다.");
    }
}
