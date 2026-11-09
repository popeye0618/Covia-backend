-- KEYS[1]: 인증코드 키
-- KEYS[2]: 실패 횟수 키
-- KEYS[3]: 인증 완료 키
--
-- ARGV[1]: 새 인증코드
-- ARGV[2]: 코드 유효시간(초)
--
-- 반환값: 1 = 저장 완료, 0 = 이미 인증 완료

if redis.call('EXISTS', KEYS[3]) == 1 then
    return 0
end

redis.call('SET', KEYS[1], ARGV[1], 'EX', ARGV[2])
redis.call('DEL', KEYS[2])

return 1