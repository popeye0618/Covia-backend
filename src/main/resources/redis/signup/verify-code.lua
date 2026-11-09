-- KEYS[1]: 인증코드 키
-- KEYS[2]: 실패 횟수 키
-- KEYS[3]: 인증 완료 키
--
-- ARGV[1]: 입력한 인증코드
-- ARGV[2]: 인증 완료 유효시간(초)
-- ARGV[3]: 최대 실패 횟수
--
-- 반환값:
--  1 = 성공
--  0 = 코드 없음 또는 만료
-- -1 = 불일치
-- -2 = 실패 횟수 초과

local failures = tonumber(redis.call('GET', KEYS[2]) or '0')

if failures >= tonumber(ARGV[3]) then
    return -2
end

local savedCode = redis.call('GET', KEYS[1])

if not savedCode then
    return 0
end

if savedCode ~= ARGV[1] then
    local count = redis.call('INCR', KEYS[2])
    local ttl = redis.call('PTTL', KEYS[1])

    redis.call('PEXPIRE', KEYS[2], ttl)

    if count >= tonumber(ARGV[3]) then
        redis.call('DEL', KEYS[1])
        return -2
    end

    return -1
end

redis.call('DEL', KEYS[1], KEYS[2])
redis.call('SET', KEYS[3], 'true', 'EX', ARGV[2])

return 1