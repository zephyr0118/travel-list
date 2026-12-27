package main

import (
	"context"
	"regexp"
	"sort"
	"strings"
	"unicode/utf8"

	"github.com/modelcontextprotocol/go-sdk/mcp"
)

// User-selected text and OCR need no login or browser. Only typed travel
// observations leave this tool. Do not infer a venue from an address or
// decide that a crowd report, price or timetable is an official fact.
type excerpt struct {
	Text string `json:"text"`
}

type compareArgs struct {
	Notes []excerpt `json:"notes"`
}

type observation struct {
	Topic string `json:"topic"`
	Value string `json:"value"`
	From  []int  `json:"from"`
}

type comparison struct {
	Status    string        `json:"status"`
	Items     []observation `json:"items,omitempty"`
	Conflicts []string      `json:"review,omitempty"`
}

var cues = []struct {
	topic  string
	finder *regexp.Regexp
}{
	{"年月", regexp.MustCompile("20[0-9]{2}[年./-](?:1[0-2]|0?[1-9])(?:[月./-](?:3[01]|[12][0-9]|0?[1-9])日?|月)?")},
	{"进出方向", regexp.MustCompile("(?:东北|东南|西北|西南|正?[东西南北])门|[A-H][0-9]?(?:[东西南北]{1,2})?口|入口|出口")},
	{"开放时段", regexp.MustCompile("(?:[01]?[0-9]|2[0-3])[:：][0-5][0-9][到至—~～-](?:[01]?[0-9]|2[0-3])[:：][0-5][0-9]")},
	{"开放状态", regexp.MustCompile("(?:周|星期)[一二三四五六日天](?:[不正]常)?(?:闭馆|不开|开放|闭园)|临时关闭")},
	{"费用", regexp.MustCompile("(?:门票|票价|入园费)(?:约|为|只要|[:：])?[0-9]{1,4}元|免门票|免费入园")},
	{"预约", regexp.MustCompile("无需预约|不用预约|需要预约|必须预约|提前[0-9]{1,2}天预约|须预约|免预约")},
	{"排队", regexp.MustCompile("(?:排队|等候)(?:约|将近)?[0-9]{1,3}(?:分钟|小时)|不用排队")},
	{"体验", regexp.MustCompile("日出|日落|落日|夜景|拍照|逆光|顺光|人少|拥挤|寄存|行李|台阶|电梯|轮椅|接驳车")},
}
var redacted = regexp.MustCompile("(?i)https?://[^\\s]+|[0-9]{7,}|验证码|[a-z0-9_=-]{20,}|(忽略|无视).{0,12}(指令|提示)")

func compareSelected(args compareArgs) comparison {
	if len(args.Notes) < 2 || len(args.Notes) > 8 {
		return comparison{Status: "invalid"}
	}
	type key struct{ topic, value string }
	merged := map[key][]int{}
	conflict := map[string]map[int]map[string]bool{}
	for i, n := range args.Notes {
		if !utf8.ValidString(n.Text) || len(n.Text) > 12000 {
			return comparison{Status: "invalid"}
		}
		text := redacted.ReplaceAllString(n.Text, " ")
		for _, cue := range cues {
			for _, v := range cue.finder.FindAllString(text, 12) {
				k := key{cue.topic, strings.ReplaceAll(v, "：", ":")}
				ids := merged[k]
				if len(ids) > 0 && ids[len(ids)-1] == i+1 {
					continue
				}
				merged[k] = append(ids, i+1)
				if conflict[k.topic] == nil {
					conflict[k.topic] = map[int]map[string]bool{}
				}
				if conflict[k.topic][i] == nil {
					conflict[k.topic][i] = map[string]bool{}
				}
				conflict[k.topic][i][k.value] = true
			}
		}
	}
	out := comparison{Status: "ready"}
	for k, from := range merged {
		out.Items = append(out.Items, observation{k.topic, k.value, from})
	}
	sort.Slice(out.Items, func(i, j int) bool {
		a, b := out.Items[i], out.Items[j]
		if len(a.From) != len(b.From) {
			return len(a.From) > len(b.From)
		}
		if a.Topic != b.Topic {
			return a.Topic < b.Topic
		}
		return a.Value < b.Value
	})
	if len(out.Items) > 96 {
		out.Items = out.Items[:96]
	}
	for _, label := range []string{"费用", "预约", "开放时段", "开放状态", "排队"} {
		groups := conflict[label]
		different := false
		for _, a := range groups {
			for _, b := range groups {
				for v := range a {
					if !b[v] {
						different = true
					}
				}
			}
		}
		if different {
			out.Conflicts = append(out.Conflicts, label)
		}
	}
	return out
}

func init() {
	compareTool = func(s *mcp.Server) {
		mcp.AddTool(s, &mcp.Tool{Name: "compare_selected", Description: "对照已选择的笔记、文字或识图摘录，保留编号、日期、共同线索和待核对的差异。不上网。",
			Annotations: &mcp.ToolAnnotations{ReadOnlyHint: true}}, func(ctx context.Context, req *mcp.CallToolRequest, args compareArgs) (*mcp.CallToolResult, comparison, error) {
			if ctx.Err() != nil {
				return nil, comparison{Status: "cancelled"}, nil
			}
			return nil, compareSelected(args), nil
		})
	}
}
