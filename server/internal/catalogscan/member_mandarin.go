package catalogscan

import (
	_ "embed"
	"strings"
	"sync"
	"unicode"
	"unicode/utf8"
)

//go:embed unihan/kMandarin.txt
var mandarinData string

var mandarinReadings = sync.OnceValue(func() map[rune]string {
	result := make(map[rune]string)
	for line := range strings.SplitSeq(mandarinData, "\n") {
		key, value, ok := strings.Cut(line, "\t")
		if ok {
			r, _ := utf8.DecodeRuneInString(key)
			result[r] = value
		}
	}
	return result
})

// 常见词优先采用最长匹配。简繁字形分别登记，同一词只投影上下文读音。
var mandarinPhrases = map[string]string{
	"重庆": "chong qing", "重慶": "chong qing", "重复": "chong fu", "重複": "chong fu",
	"重新": "chong xin", "重逢": "chong feng", "重来": "chong lai", "重來": "chong lai",
	"重要": "zhong yao", "重量": "zhong liang", "重唱": "chong chang", "重阳": "chong yang",
	"重陽": "chong yang", "千重山": "qian chong shan", "一重山": "yi chong shan",
	"音乐": "yin yue", "音樂": "yin yue", "民乐": "min yue", "民樂": "min yue",
	"乐曲": "yue qu", "樂曲": "yue qu", "乐队": "yue dui", "樂隊": "yue dui",
	"乐章": "yue zhang", "樂章": "yue zhang", "乐器": "yue qi", "樂器": "yue qi",
	"快乐": "kuai le", "快樂": "kuai le", "欢乐": "huan le", "歡樂": "huan le",
	"长大": "zhang da", "長大": "zhang da", "成长": "cheng zhang", "成長": "cheng zhang",
	"长安": "chang an", "長安": "chang an", "长夜": "chang ye", "長夜": "chang ye",
	"长江": "chang jiang", "長江": "chang jiang", "长城": "chang cheng", "長城": "chang cheng",
	"银行": "yin hang", "銀行": "yin hang", "同行": "tong xing",
	"行走": "xing zou", "旅行": "lv xing", "飞行": "fei xing", "飛行": "fei xing",
	"行业": "hang ye", "行業": "hang ye", "一行": "yi hang", "行列": "hang lie",
	"朝阳": "zhao yang", "朝陽": "zhao yang", "朝霞": "zhao xia", "朝夕": "zhao xi",
	"朝向": "chao xiang", "明朝": "ming chao", "曾经": "ceng jing", "曾經": "ceng jing",
	"曾祖": "zeng zu", "柏林": "bo lin", "给予": "ji yu", "給予": "ji yu",
	"角色": "jue se", "角落": "jiao luo", "单于": "chan yu", "單于": "chan yu",
	"单曲": "dan qu", "單曲": "dan qu", "落下": "luo xia", "落枕": "lao zhen",
	"了解": "liao jie", "了却": "liao que", "了卻": "liao que", "忘不了": "wang bu liao",
	"觉醒": "jue xing", "覺醒": "jue xing", "睡觉": "shui jiao", "睡覺": "shui jiao",
	"传说": "chuan shuo", "傳說": "chuan shuo", "自传": "zi zhuan", "自傳": "zi zhuan",
	"厦门": "xia men", "廈門": "xia men", "大厦": "da sha", "大廈": "da sha",
	"小调": "xiao diao", "小調": "xiao diao", "调音": "tiao yin", "調音": "tiao yin",
	"曲折": "qu zhe", "和声": "he sheng", "和聲": "he sheng", "附和": "fu he",
}

func mandarinVariants(value string) (string, string) {
	readings := mandarinReadings()
	runes := []rune(value)
	var pinyin, initial strings.Builder
	var han, afterLatin bool
	put := func(part string) {
		pinyin.WriteString(part)
		initial.WriteByte(part[0])
	}
	for pos := 0; pos < len(runes); {
		r := runes[pos]
		if unicode.Is(unicode.Han, r) {
			var phrase string
			var width int
			for width = min(3, len(runes)-pos); width > 1; width-- {
				phrase = mandarinPhrases[string(runes[pos:pos+width])]
				if phrase != "" {
					break
				}
			}
			if phrase != "" {
				for syllable := range strings.SplitSeq(phrase, " ") {
					put(syllable)
				}
			} else if part, ok := readings[r]; ok {
				put(part)
			} else {
				pinyin.WriteByte(' ')
				initial.WriteByte(' ')
			}
			han, afterLatin = true, false
			pos += width
			continue
		}
		if unicode.IsLetter(r) || unicode.IsDigit(r) {
			pinyin.WriteRune(r)
			if !afterLatin {
				initial.WriteRune(r)
			}
			afterLatin = true
		} else {
			afterLatin = false
			if !unicode.IsSpace(r) {
				pinyin.WriteByte(' ')
				initial.WriteByte(' ')
			}
		}
		pos++
	}
	if !han {
		return "", ""
	}
	return foldSearch(pinyin.String()), foldSearch(initial.String())
}
